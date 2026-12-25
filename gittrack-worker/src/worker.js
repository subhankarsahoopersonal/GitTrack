const GH_GRAPHQL_URL = "https://api.github.com/graphql";
const KV_KEY_USERS = "firestore_users_snapshot";
const KV_KEY_STATE = "notifier_state_v1";

const PUSH_BURST_WINDOW_SEC = 15 * 60; // 15 min window to count multi-commit pushes
const PRIVATE_GRACE_WINDOW_SEC = 3 * 60; // Avoid double-alerting right after a public push
const GRAPHQL_BATCH_SIZE = 15;

export default {
  async scheduled(event, env, ctx) {
    ctx.waitUntil(runNotifier(env, "normal", false));
  },

  // Manual trigger endpoint for testing & forcing cache refresh:
  // curl.exe -H "Authorization: Bearer YOUR_ADMIN_SECRET" "https://gittrack-notifier.<subdomain>.workers.dev/?mode=test_ping"
  async fetch(request, env) {
      const url = new URL(request.url);

      // Public OAuth routes for GitTrack Android app (v2.0.0)
      if (url.pathname === "/auth/github/start" && request.method === "GET") {
        return handleGithubOAuthStart(url, env);
      }
      if (url.pathname === "/auth/github/callback" && request.method === "GET") {
        return handleGithubOAuthCallback(url, env);
      }
      if (url.pathname === "/auth/github/exchange" && request.method === "POST") {
        return handleGithubOAuthExchange(request, env);
      }
      if (url.pathname === "/auth/github/refresh" && request.method === "POST") {
        return handleGithubOAuthRefresh(request, env);
      }

      // Existing admin routes (?mode=test_ping, ?mode=normal, ?mode=refresh_cache)
      const authHeader = request.headers.get("Authorization") || "";
      const bearer = authHeader.startsWith("Bearer ") ? authHeader.slice(7).trim() : "";
      const queryKey = url.searchParams.get("key") || "";

      if (!env.ADMIN_TRIGGER_SECRET || (bearer !== env.ADMIN_TRIGGER_SECRET && queryKey !== env.ADMIN_TRIGGER_SECRET)) {
        return jsonResponse({ ok: false, error: "Unauthorized" }, 401);
      }

      try {
        const mode = (url.searchParams.get("mode") || "normal").toLowerCase();
        const forceRefreshUsers = url.searchParams.get("refresh") === "1" || mode === "refresh_cache";
        const summary = await runNotifier(env, mode, forceRefreshUsers);
        return jsonResponse({ ok: true, mode, summary }, 200);
      } catch (err) {
        console.error(err);
        return jsonResponse({ ok: false, error: err?.message || String(err) }, 500);
      }
    },
};

// ============================================================================
// MAIN ORCHESTRATOR
// ============================================================================

async function runNotifier(env, mode = "normal", forceRefreshUsers = false) {
  const startedAt = Date.now();
  const logs = [];
  const log = (msg) => {
    console.log(msg);
    logs.push(msg);
  };

  const ghToken = (env.GH_API_TOKEN || "").trim();
  if (!ghToken) {
    throw new Error("Missing GH_API_TOKEN secret");
  }

  const projectId = env.FIREBASE_PROJECT_ID || "github-commit-tracker-6969";
  const users = await getUsersSnapshot(env, projectId, forceRefreshUsers);
  log(`Loaded ${users.length} user(s) | mode=${mode}`);

  if (mode === "refresh_cache") {
    return { elapsedMs: Date.now() - startedAt, users: users.length, logs };
  }

  if (mode === "test_ping") {
    let sent = 0;
    for (const user of users) {
      if (!user.fcmToken) continue;
      const ok = await sendFcmPush(
        env.FIREBASE_GCP,
        projectId,
        user,
        "GitTrack Worker Connected",
        `1-minute Cloudflare push pipeline verified for @${user.githubHandle || "developer"}.`,
        "friend_alert",
        "home",
        log
      );
      if (ok) sent++;
    }
    return { elapsedMs: Date.now() - startedAt, sent, logs };
  }

  const state = (await env.GITTRACK_KV.get(KV_KEY_STATE, { type: "json" })) || {
    friends: {},
    streakAlertDates: {},
    weeklyDigestDates: {},
  };
  let stateDirty = false;

  const ist = getIstClock();
  const utcToday = new Date().toISOString().slice(0, 10);

  // --------------------------------------------------------------------------
  // 1. FRIEND REAL-TIME COMMITS, PRS, NEW REPOS & PRIVATE COMMITS
  // --------------------------------------------------------------------------
  if (mode === "normal") {
    const uniqueFriends = new Set();
    for (const user of users) {
      if (!user.fcmToken || !user.fcmFriendAlerts) continue;
      for (const dev of user.trackedDevelopers) {
        if (!dev.isMuted && dev.username) {
          uniqueFriends.add(dev.username.toLowerCase());
        }
      }
    }

    if (uniqueFriends.size > 0) {
      const activityMap = await fetchBatchedFriendActivity([...uniqueFriends], ghToken, log);

      for (const user of users) {
        if (!user.fcmToken || !user.fcmFriendAlerts) continue;

        for (const dev of user.trackedDevelopers) {
          if (dev.isMuted || !dev.username) continue;
          const lower = dev.username.toLowerCase();
          const activity = activityMap.get(lower);
          if (!activity) continue;

          const stateKey = `${user.uid}:${lower}`;
          const prev = state.friends[stateKey];
          const displayUser = activity.login || dev.username;
          const nowSec = Math.floor(Date.now() / 1000);

          if (!prev) {
            state.friends[stateKey] = {
              lastPushTs: activity.latestPush?.pushedTs || 0,
              lastRepoCreatedTs: activity.latestRepoCreatedTs || 0,
              lastPrId: activity.latestPr?.id || "",
              lastTodayDate: utcToday,
              lastTodayCount: activity.todayCount,
            };
            stateDirty = true;
            log(`Baseline saved for @${displayUser} (user ${user.uid})`);
            continue;
          }

          let alertPayload = null;
          let triggeredPublicPush = false;

          // A. Brand-new repository created
          if (
            activity.latestRepoCreated &&
            activity.latestRepoCreatedTs > (prev.lastRepoCreatedTs || 0)
          ) {
            alertPayload = {
              title: `@${displayUser} created a new repo`,
              body: `New repository: ${activity.latestRepoCreated.name}`,
            };
            prev.lastRepoCreatedTs = activity.latestRepoCreatedTs;
            prev.lastPushTs = Math.max(prev.lastPushTs || 0, activity.latestPush?.pushedTs || 0);
            triggeredPublicPush = true;
            stateDirty = true;
          }

          // B. Real-time public push
          if (
            !alertPayload &&
            activity.latestPush &&
            activity.latestPush.pushedTs > (prev.lastPushTs || 0)
          ) {
            const count = activity.latestPush.commitCount || 1;
            const word = count === 1 ? "commit" : "commits";
            alertPayload = {
              title: `@${displayUser} pushed code`,
              body: `Pushed ${count} ${word} to ${activity.latestPush.repo}`,
            };
            prev.lastPushTs = activity.latestPush.pushedTs;
            triggeredPublicPush = true;
            stateDirty = true;
          }

          // C. Newly opened/merged PR
          if (
            !alertPayload &&
            activity.latestPr &&
            activity.latestPr.id &&
            activity.latestPr.id !== prev.lastPrId
          ) {
            const verb = activity.latestPr.state === "MERGED" ? "merged" : "opened";
            alertPayload = {
              title: `@${displayUser} ${verb} a PR`,
              body: `Pull request ${verb} on ${activity.latestPr.repo}`,
            };
            prev.lastPrId = activity.latestPr.id;
            stateDirty = true;
          }

          // D. Private-repo commit detection (via daily contribution counter)
          const sameDay = prev.lastTodayDate === utcToday;
          const prevCount = sameDay ? (prev.lastTodayCount || 0) : 0;
          const withinPublicGrace = nowSec - (prev.lastPushTs || 0) <= PRIVATE_GRACE_WINDOW_SEC;

          if (!alertPayload && !triggeredPublicPush && activity.todayCount > prevCount) {
            if (!withinPublicGrace) {
              const delta = activity.todayCount - prevCount;
              const word = delta === 1 ? "commit" : "commits";
              alertPayload = {
                title: `@${displayUser} pushed code`,
                body: `Made ${delta} new ${word} (private repo)`,
              };
            }
            prev.lastTodayDate = utcToday;
            prev.lastTodayCount = activity.todayCount;
            stateDirty = true;
          } else if (
            triggeredPublicPush ||
            !sameDay ||
            activity.todayCount > (prev.lastTodayCount || 0)
          ) {
            if (prev.lastTodayDate !== utcToday || prev.lastTodayCount !== activity.todayCount) {
              prev.lastTodayDate = utcToday;
              prev.lastTodayCount = activity.todayCount;
              stateDirty = true;
            }
          }

          if (alertPayload) {
            await sendFcmPush(
              env.FIREBASE_GCP,
              projectId,
              user,
              alertPayload.title,
              alertPayload.body,
              "friend_alert",
              "home",
              log
            );
          }
        }
      }
    }
  }

  // --------------------------------------------------------------------------
  // 2. DAILY STREAK GUARD (20:00–23:59 IST) & WEEKLY DIGEST (SUN >= 09:00 IST)
  // --------------------------------------------------------------------------
  const streakUsers = users.filter((u) => {
    if (!u.fcmToken || !u.githubHandle) return false;
    if (mode === "force_streak_guard") return true;
    if (mode !== "normal" || !u.fcmStreakGuard) return false;
    const inWindow = ist.hour >= 20 && ist.hour <= 23;
    return inWindow && state.streakAlertDates[u.uid] !== ist.date;
  });

  const weeklyUsers = users.filter((u) => {
    if (!u.fcmToken || !u.githubHandle) return false;
    if (mode === "force_weekly_digest") return true;
    if (mode !== "normal" || !u.fcmWeeklyDigest) return false;
    const isSundayMorning = ist.dayOfWeek === 0 && ist.hour >= 9;
    return isSundayMorning && state.weeklyDigestDates[u.uid] !== ist.date;
  });

  if (streakUsers.length > 0 || weeklyUsers.length > 0) {
    const handlesNeeded = new Set();
    for (const u of streakUsers) handlesNeeded.add(u.githubHandle.toLowerCase());
    for (const u of weeklyUsers) {
      handlesNeeded.add(u.githubHandle.toLowerCase());
      for (const dev of u.trackedDevelopers) {
        if (dev.username) handlesNeeded.add(dev.username.toLowerCase());
      }
    }

    const contribMap = await fetchBatchedFullContributions([...handlesNeeded], ghToken, log);

    for (const u of streakUsers) {
      const days = contribMap.get(u.githubHandle.toLowerCase());
      if (!days || days.length === 0) continue;

      const todayEntry = days.find((d) => d.date === utcToday) || days[days.length - 1];
      const todayCount = todayEntry?.count || 0;

      if (mode !== "force_streak_guard" && todayCount > 0) {
        state.streakAlertDates[u.uid] = ist.date;
        stateDirty = true;
        continue;
      }

      const activeStreak = computeActiveStreak(days);
      const body =
        activeStreak > 0
          ? `Your ${activeStreak}-day streak is at risk! Push a commit for @${u.githubHandle} before midnight.`
          : `No commits detected today for @${u.githubHandle}. Push code to start a new streak.`;

      const sent = await sendFcmPush(
        env.FIREBASE_GCP,
        projectId,
        u,
        "Protect your GitHub streak!",
        body,
        "streak_guard",
        "streaks",
        log
      );

      if (sent && mode !== "force_streak_guard") {
        state.streakAlertDates[u.uid] = ist.date;
        stateDirty = true;
      }
    }

    for (const u of weeklyUsers) {
      const seen = new Set();
      const participants = [u.githubHandle, ...u.trackedDevelopers.map((d) => d.username)].filter(
        (h) => {
          if (!h) return false;
          const lower = h.toLowerCase();
          if (seen.has(lower)) return false;
          seen.add(lower);
          return true;
        }
      );

      const scores = participants
        .map((handle) => {
          const days = contribMap.get(handle.toLowerCase()) || [];
          const weeklyCommits = days.slice(-7).reduce((sum, d) => sum + (d.count || 0), 0);
          return { handle, weeklyCommits };
        })
        .sort((a, b) => b.weeklyCommits - a.weeklyCommits);

      if (scores.length === 0) continue;

      const userIdx = scores.findIndex(
        (s) => s.handle.toLowerCase() === u.githubHandle.toLowerCase()
      );
      const userRank = userIdx >= 0 ? userIdx + 1 : 1;
      const userCommits = userIdx >= 0 ? scores[userIdx].weeklyCommits : 0;
      const leader = scores[0];

      const body =
        leader.handle.toLowerCase() === u.githubHandle.toLowerCase()
          ? `You finished #1 this week with ${userCommits} commits!`
          : `You ranked #${userRank}/${scores.length} with ${userCommits} commits. @${leader.handle} leads with ${leader.weeklyCommits}.`;

      const sent = await sendFcmPush(
        env.FIREBASE_GCP,
        projectId,
        u,
        "Weekly Leaderboard Digest",
        body,
        "weekly_digest",
        "ranks",
        log
      );

      if (sent && mode !== "force_weekly_digest") {
        state.weeklyDigestDates[u.uid] = ist.date;
        stateDirty = true;
      }
    }
  }

  if (stateDirty) {
    await env.GITTRACK_KV.put(KV_KEY_STATE, JSON.stringify(state));
  }

  return {
    elapsedMs: Date.now() - startedAt,
    stateUpdated: stateDirty,
    logs,
  };
}

// ============================================================================
// BATCHED GITHUB GRAPHQL (1 REQUEST FOR UP TO 15 DEVELOPERS)
// ============================================================================

async function fetchBatchedFriendActivity(usernames, ghToken, log) {
  const result = new Map();
  const now = new Date();
  const fromIso = new Date(now.getTime() - 2 * 24 * 60 * 60 * 1000).toISOString();
  const toIso = now.toISOString();
  const utcToday = toIso.slice(0, 10);

  for (let i = 0; i < usernames.length; i += GRAPHQL_BATCH_SIZE) {
    const chunk = usernames.slice(i, i + GRAPHQL_BATCH_SIZE);
    const varDefs = ["$from: DateTime!", "$to: DateTime!"];
    const fields = [];
    const variables = { from: fromIso, to: toIso };

    chunk.forEach((username, idx) => {
      const varName = `u${idx}`;
      varDefs.push(`$${varName}: String!`);
      variables[varName] = username;
      fields.push(`
        ${varName}: user(login: $${varName}) {
          login
          repositories(first: 3, ownerAffiliations: [OWNER], orderBy: {field: PUSHED_AT, direction: DESC}) {
            nodes {
              name
              createdAt
              pushedAt
              defaultBranchRef {
                target {
                  ... on Commit {
                    history(first: 5) {
                      nodes {
                        committedDate
                      }
                    }
                  }
                }
              }
            }
          }
          pullRequests(first: 1, orderBy: {field: CREATED_AT, direction: DESC}) {
            nodes {
              id
              state
              repository {
                name
              }
            }
          }
          contributionsCollection(from: $from, to: $to) {
            contributionCalendar {
              weeks {
                contributionDays {
                  date
                  contributionCount
                }
              }
            }
          }
        }
      `);
    });

    const query = `query(${varDefs.join(", ")}) { ${fields.join("\n")} }`;
    const data = await runGitHubGraphQL(query, variables, ghToken, log);
    if (!data) continue;

    chunk.forEach((username, idx) => {
      const userObj = data[`u${idx}`];
      if (!userObj) return;

      const repoNodes = userObj.repositories?.nodes || [];
      let latestPush = null;
      let latestRepoCreated = null;
      let latestRepoCreatedTs = 0;

      for (const repo of repoNodes) {
        if (!repo) continue;
        const pushedTs = parseIsoSec(repo.pushedAt);
        const createdTs = parseIsoSec(repo.createdAt);

        if (createdTs > latestRepoCreatedTs) {
          latestRepoCreatedTs = createdTs;
          latestRepoCreated = { name: repo.name, createdTs };
        }

        if (pushedTs > (latestPush?.pushedTs || 0)) {
          const history = repo.defaultBranchRef?.target?.history?.nodes || [];
          let commitCount = 1;
          if (history.length > 0) {
            const firstTs = parseIsoSec(history[0].committedDate);
            if (firstTs && Math.abs(pushedTs - firstTs) <= PUSH_BURST_WINDOW_SEC) {
              commitCount = Math.max(
                1,
                history.filter((c) => {
                  const ts = parseIsoSec(c.committedDate);
                  return ts && Math.abs(firstTs - ts) <= PUSH_BURST_WINDOW_SEC;
                }).length
              );
            }
          }
          latestPush = { repo: repo.name, pushedTs, commitCount };
        }
      }

      const prNode = userObj.pullRequests?.nodes?.[0];
      const latestPr = prNode
        ? {
            id: prNode.id,
            state: prNode.state,
            repo: prNode.repository?.name || "repository",
          }
        : null;

      let todayCount = 0;
      const weeks = userObj.contributionsCollection?.contributionCalendar?.weeks || [];
      for (const week of weeks) {
        for (const day of week.contributionDays || []) {
          if (day.date === utcToday) {
            todayCount = day.contributionCount || 0;
          }
        }
      }

      result.set(username.toLowerCase(), {
        login: userObj.login || username,
        latestPush,
        latestRepoCreated,
        latestRepoCreatedTs,
        latestPr,
        todayCount,
      });
    });
  }

  return result;
}

async function fetchBatchedFullContributions(usernames, ghToken, log) {
  const result = new Map();

  for (let i = 0; i < usernames.length; i += GRAPHQL_BATCH_SIZE) {
    const chunk = usernames.slice(i, i + GRAPHQL_BATCH_SIZE);
    const varDefs = [];
    const fields = [];
    const variables = {};

    chunk.forEach((username, idx) => {
      const varName = `u${idx}`;
      varDefs.push(`$${varName}: String!`);
      variables[varName] = username;
      fields.push(`
        ${varName}: user(login: $${varName}) {
          contributionsCollection {
            contributionCalendar {
              weeks {
                contributionDays {
                  date
                  contributionCount
                }
              }
            }
          }
        }
      `);
    });

    const query = `query(${varDefs.join(", ")}) { ${fields.join("\n")} }`;
    const data = await runGitHubGraphQL(query, variables, ghToken, log);
    if (!data) continue;

    chunk.forEach((username, idx) => {
      const weeks =
        data[`u${idx}`]?.contributionsCollection?.contributionCalendar?.weeks || [];
      const days = [];
      for (const week of weeks) {
        for (const d of week.contributionDays || []) {
          if (d.date) {
            days.push({ date: d.date, count: d.contributionCount || 0 });
          }
        }
      }
      days.sort((a, b) => a.date.localeCompare(b.date));
      result.set(username.toLowerCase(), days);
    });
  }

  return result;
}

async function runGitHubGraphQL(query, variables, ghToken, log) {
  const resp = await fetch(GH_GRAPHQL_URL, {
    method: "POST",
    headers: {
      Authorization: `Bearer ${ghToken}`,
      "User-Agent": "GitTrack-Cloudflare-Worker",
      "Content-Type": "application/json",
      Accept: "application/vnd.github+json",
    },
    body: JSON.stringify({ query, variables }),
  });

  if (!resp.ok) {
    log(`GitHub GraphQL HTTP ${resp.status}`);
    return null;
  }

  const payload = await resp.json();
  if (payload.errors && !payload.data) {
    log(`GitHub GraphQL error: ${payload.errors[0]?.message || "unknown"}`);
    return null;
  }
  return payload.data || null;
}

// ============================================================================
// FIRESTORE REST API (KEYLESS VIA FEDERATED CREDENTIALS) + KV SNAPSHOT CACHE
// ============================================================================

async function getUsersSnapshot(env, projectId, forceRefresh) {
  if (!forceRefresh) {
    const cached = await env.GITTRACK_KV.get(KV_KEY_USERS, { type: "json" });
    if (Array.isArray(cached)) {
      return cached;
    }
  }

  const baseUrl = `https://firestore.googleapis.com/v1/projects/${projectId}/databases/(default)/documents`;
  const userDocs = await fetchFirestoreCollection(env.FIREBASE_GCP, `${baseUrl}/users`);

  const users = await Promise.all(
    userDocs.map(async (doc) => {
      const uid = doc.name.split("/").pop();
      const fields = parseFirestoreFields(doc.fields);
      const trackedDocs = await fetchFirestoreCollection(
        env.FIREBASE_GCP,
        `${baseUrl}/users/${uid}/tracked_developers`
      );

      const trackedDevelopers = trackedDocs
        .map((tDoc) => {
          const tf = parseFirestoreFields(tDoc.fields);
          return {
            username: (tf.username || "").trim(),
            isMuted: Boolean(tf.isMuted),
          };
        })
        .filter((d) => d.username);

      return {
        uid,
        githubHandle: (fields.githubHandle || "").trim(),
        fcmToken: (fields.fcmToken || "").trim(),
        fcmFriendAlerts: fields.fcm_friend_alerts !== false,
        fcmStreakGuard: fields.fcm_streak_guard !== false,
        fcmWeeklyDigest: Boolean(fields.fcm_weekly_digest),
        trackedDevelopers,
      };
    })
  );

  const ttlSec = Math.max(60, parseInt(env.USERS_CACHE_TTL_SEC || "900", 10));
  await env.GITTRACK_KV.put(KV_KEY_USERS, JSON.stringify(users), {
    expirationTtl: ttlSec,
  });

  return users;
}

async function fetchFirestoreCollection(gcpBinding, collectionUrl) {
  const docs = [];
  let pageToken = "";

  do {
    const url = pageToken
      ? `${collectionUrl}?pageSize=100&pageToken=${encodeURIComponent(pageToken)}`
      : `${collectionUrl}?pageSize=100`;

    const resp = await gcpBinding.fetch(url);

    if (!resp.ok) {
      throw new Error(`Firestore GET failed (${resp.status}) for ${collectionUrl}: ${await resp.text()}`);
    }

    const data = await resp.json();
    if (Array.isArray(data.documents)) {
      docs.push(...data.documents);
    }
    pageToken = data.nextPageToken || "";
  } while (pageToken);

  return docs;
}

async function clearStaleFcmToken(gcpBinding, projectId, uid) {
  const url = `https://firestore.googleapis.com/v1/projects/${projectId}/databases/(default)/documents/users/${encodeURIComponent(
    uid
  )}?updateMask.fieldPaths=fcmToken`;

  await gcpBinding.fetch(url, {
    method: "PATCH",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ fields: {} }),
  });
}

function parseFirestoreFields(fields = {}) {
  const out = {};
  for (const [key, val] of Object.entries(fields)) {
    if ("stringValue" in val) out[key] = val.stringValue;
    else if ("booleanValue" in val) out[key] = val.booleanValue;
    else if ("integerValue" in val) out[key] = Number(val.integerValue);
    else if ("doubleValue" in val) out[key] = Number(val.doubleValue);
    else if ("nullValue" in val) out[key] = null;
  }
  return out;
}

// ============================================================================
// FCM HTTP v1 PUSH DELIVERY (KEYLESS VIA FEDERATED CREDENTIALS)
// ============================================================================

async function sendFcmPush(gcpBinding, projectId, user, title, body, alertType, targetTab, log) {
  const channelId =
    alertType === "streak_guard" ? "gittrack_streak_guard" : "gittrack_friend_alerts";
  const accentColor = alertType === "streak_guard" ? "#FDBA74" : "#39FF88";

  const resp = await gcpBinding.fetch(
    `https://fcm.googleapis.com/v1/projects/${projectId}/messages:send`,
    {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        message: {
          token: user.fcmToken,
          notification: { title, body },
          data: {
            type: alertType,
            target_tab: targetTab,
            title,
            body,
          },
          android: {
            priority: "HIGH",
            notification: {
              channel_id: channelId,
              color: accentColor,
            },
          },
        },
      }),
    }
  );

  if (resp.ok) {
    log(`[SENT] (${alertType}) ${title} — ${body}`);
    return true;
  }

  const errText = await resp.text();
  log(`[FCM ERROR ${resp.status}] ${errText}`);

  if (errText.includes("UNREGISTERED")) {
    await clearStaleFcmToken(gcpBinding, projectId, user.uid);
    log(`Cleared stale fcmToken for user ${user.uid}`);
  }
  return false;
}

// ============================================================================
// HELPERS
// ============================================================================

function computeActiveStreak(days) {
  if (!days || days.length === 0) return 0;
  let idx = days.length - 1;
  if ((days[idx]?.count || 0) === 0) idx--;
  let streak = 0;
  while (idx >= 0 && (days[idx]?.count || 0) > 0) {
    streak++;
    idx--;
  }
  return streak;
}

function getIstClock() {
  const istDate = new Date(Date.now() + 5.5 * 60 * 60 * 1000);
  const yyyy = istDate.getUTCFullYear();
  const mm = String(istDate.getUTCMonth() + 1).padStart(2, "0");
  const dd = String(istDate.getUTCDate()).padStart(2, "0");
  return {
    date: `${yyyy}-${mm}-${dd}`,
    hour: istDate.getUTCHours(),
    dayOfWeek: istDate.getUTCDay(), // 0 = Sunday
  };
}

function parseIsoSec(iso) {
  if (!iso) return 0;
  const ms = Date.parse(iso);
  return Number.isNaN(ms) ? 0 : Math.floor(ms / 1000);
}

function jsonResponse(obj, status = 200) {
  return new Response(JSON.stringify(obj, null, 2), {
    status,
    headers: { "Content-Type": "application/json" },
  });
}

// ============================================================================
// GITHUB APP OAUTH ROUTES (v2.0.0 — SINGLE-USE TICKET + 8H AUTO-REFRESH)
// ============================================================================

const GH_AUTHORIZE_URL = "https://github.com/login/oauth/authorize";
const GH_ACCESS_TOKEN_URL = "https://github.com/login/oauth/access_token";
const GH_USER_URL = "https://api.github.com/user";
const APP_CALLBACK_SCHEME = "gittrack://oauth/callback";
const KV_OAUTH_TICKET_PREFIX = "oauth_ticket:";

function handleGithubOAuthStart(url, env) {
  const clientId = (env.GITHUB_CLIENT_ID || "").trim();
  if (!clientId) {
    return jsonResponse({ ok: false, error: "Missing GITHUB_CLIENT_ID secret" }, 500);
  }

  const state = (url.searchParams.get("state") || "").trim();
  if (!state || state.length < 16 || state.length > 128) {
    return jsonResponse({ ok: false, error: "Invalid OAuth state parameter" }, 400);
  }

  const redirectUri = `${url.origin}/auth/github/callback`;
  const authUrl = new URL(GH_AUTHORIZE_URL);
  authUrl.searchParams.set("client_id", clientId);
  authUrl.searchParams.set("redirect_uri", redirectUri);
  authUrl.searchParams.set("state", state);

  return Response.redirect(authUrl.toString(), 302);
}

async function handleGithubOAuthCallback(url, env) {
  const error = url.searchParams.get("error");
  const state = (url.searchParams.get("state") || "").trim();
  const code = (url.searchParams.get("code") || "").trim();

  if (error) {
    const deepLink = `${APP_CALLBACK_SCHEME}?error=${encodeURIComponent(error)}&state=${encodeURIComponent(state)}`;
    return htmlRedirectResponse(deepLink, "GitHub authorization was cancelled.");
  }

  if (!code || !state) {
    return htmlRedirectResponse(
      `${APP_CALLBACK_SCHEME}?error=missing_code`,
      "Missing authorization code from GitHub."
    );
  }

  const tokenResp = await fetch(GH_ACCESS_TOKEN_URL, {
    method: "POST",
    headers: {
      Accept: "application/json",
      "Content-Type": "application/json",
      "User-Agent": "GitTrack-Cloudflare-Worker",
    },
    body: JSON.stringify({
      client_id: (env.GITHUB_CLIENT_ID || "").trim(),
      client_secret: (env.GITHUB_CLIENT_SECRET || "").trim(),
      code,
      redirect_uri: `${url.origin}/auth/github/callback`,
    }),
  });

  const tokenData = await tokenResp.json();
  if (!tokenResp.ok || tokenData.error || !tokenData.access_token) {
    const errCode = tokenData.error || "token_exchange_failed";
    return htmlRedirectResponse(
      `${APP_CALLBACK_SCHEME}?error=${encodeURIComponent(errCode)}&state=${encodeURIComponent(state)}`,
      "Could not complete GitHub sign-in."
    );
  }

  // Fetch verified GitHub login & avatar so Android auto-links the user's handle
  const userResp = await fetch(GH_USER_URL, {
    headers: {
      Authorization: `Bearer ${tokenData.access_token}`,
      Accept: "application/vnd.github+json",
      "User-Agent": "GitTrack-Cloudflare-Worker",
    },
  });
  const ghUser = userResp.ok ? await userResp.json() : {};

  const nowMs = Date.now();
  const expiresInSec = Number(tokenData.expires_in || 28800); // 8 hours default
  const refreshExpiresInSec = Number(tokenData.refresh_token_expires_in || 15897600); // 6 months

  // Store tokens in a 3-minute, single-use KV ticket (never leak tokens in deep-link URLs)
  const ticket = generateRandomHex(24);
  await env.GITTRACK_KV.put(
    `${KV_OAUTH_TICKET_PREFIX}${ticket}`,
    JSON.stringify({
      state,
      accessToken: tokenData.access_token,
      refreshToken: tokenData.refresh_token || "",
      expiresAtMs: nowMs + expiresInSec * 1000,
      refreshExpiresAtMs: nowMs + refreshExpiresInSec * 1000,
      login: ghUser.login || "",
      avatarUrl: ghUser.avatar_url || "",
    }),
    { expirationTtl: 180 }
  );

  const deepLink = `${APP_CALLBACK_SCHEME}?ticket=${encodeURIComponent(ticket)}&state=${encodeURIComponent(state)}`;
  return htmlRedirectResponse(deepLink, `Connected @${ghUser.login || "GitHub"}. Returning to GitTrack...`);
}

async function handleGithubOAuthExchange(request, env) {
  let body;
  try {
    body = await request.json();
  } catch {
    return jsonResponse({ ok: false, error: "Invalid JSON body" }, 400);
  }

  const ticket = (body?.ticket || "").trim();
  const state = (body?.state || "").trim();
  if (!ticket || !state) {
    return jsonResponse({ ok: false, error: "Missing ticket or state" }, 400);
  }

  const kvKey = `${KV_OAUTH_TICKET_PREFIX}${ticket}`;
  const stored = await env.GITTRACK_KV.get(kvKey, { type: "json" });
  if (!stored) {
    return jsonResponse({ ok: false, error: "Ticket expired or already used" }, 401);
  }

  // Delete immediately to guarantee single-use
  await env.GITTRACK_KV.delete(kvKey);

  if (stored.state !== state) {
    return jsonResponse({ ok: false, error: "OAuth state mismatch" }, 403);
  }

  return jsonResponse(
    {
      ok: true,
      accessToken: stored.accessToken,
      refreshToken: stored.refreshToken,
      expiresAtMs: stored.expiresAtMs,
      refreshExpiresAtMs: stored.refreshExpiresAtMs,
      login: stored.login,
      avatarUrl: stored.avatarUrl,
    },
    200
  );
}

async function handleGithubOAuthRefresh(request, env) {
  let body;
  try {
    body = await request.json();
  } catch {
    return jsonResponse({ ok: false, error: "Invalid JSON body" }, 400);
  }

  const refreshToken = (body?.refreshToken || "").trim();
  if (!refreshToken) {
    return jsonResponse({ ok: false, error: "Missing refreshToken" }, 400);
  }

  const resp = await fetch(GH_ACCESS_TOKEN_URL, {
    method: "POST",
    headers: {
      Accept: "application/json",
      "Content-Type": "application/json",
      "User-Agent": "GitTrack-Cloudflare-Worker",
    },
    body: JSON.stringify({
      client_id: (env.GITHUB_CLIENT_ID || "").trim(),
      client_secret: (env.GITHUB_CLIENT_SECRET || "").trim(),
      grant_type: "refresh_token",
      refresh_token: refreshToken,
    }),
  });

  const data = await resp.json();
  if (!resp.ok || data.error || !data.access_token) {
    return jsonResponse(
      { ok: false, error: data.error || "refresh_failed", description: data.error_description || "" },
      401
    );
  }

  const nowMs = Date.now();
  return jsonResponse(
    {
      ok: true,
      accessToken: data.access_token,
      refreshToken: data.refresh_token || refreshToken,
      expiresAtMs: nowMs + Number(data.expires_in || 28800) * 1000,
      refreshExpiresAtMs: nowMs + Number(data.refresh_token_expires_in || 15897600) * 1000,
    },
    200
  );
}

function generateRandomHex(byteCount) {
  const bytes = new Uint8Array(byteCount);
  crypto.getRandomValues(bytes);
  return Array.from(bytes, (b) => b.toString(16).padStart(2, "0")).join("");
}

function htmlRedirectResponse(deepLink, subtitle) {
  const html = `<!doctype html>
<html>
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width,initial-scale=1" />
  <title>Returning to GitTrack</title>
  <meta http-equiv="refresh" content="0;url=${deepLink}" />
  <style>
    body { background:#0B0D12; color:#F9FAFB; font-family:system-ui,sans-serif; display:flex; align-items:center; justify-content:center; min-height:100vh; margin:0; padding:24px; text-align:center; }
    .card { max-width:340px; }
    a { display:inline-block; margin-top:20px; padding:12px 24px; border-radius:12px; background:#39FF88; color:#0B0D12; font-weight:700; text-decoration:none; }
  </style>
</head>
<body>
  <div class="card">
    <h2>GitTrack</h2>
    <p>${subtitle}</p>
    <a href="${deepLink}">Open GitTrack</a>
  </div>
  <script>window.location.replace(${JSON.stringify(deepLink)});</script>
</body>
</html>`;
  return new Response(html, {
    status: 200,
    headers: { "Content-Type": "text/html; charset=utf-8", "Cache-Control": "no-store" },
  });
}