import datetime
import os
import requests
import firebase_admin
from firebase_admin import firestore, messaging

firebase_admin.initialize_app(
    options={"projectId": os.environ["GOOGLE_CLOUD_PROJECT"]}
)
db = firestore.client()

GH_TOKEN = (os.environ.get("GH_API_TOKEN") or "").strip()
GH_GRAPHQL_URL = "https://api.github.com/graphql"

GH_HEADERS = {
    "User-Agent": "GitTrack-Notifier",
    "Accept": "application/vnd.github+json",
    "Cache-Control": "no-cache",
}
if GH_TOKEN:
    GH_HEADERS["Authorization"] = f"Bearer {GH_TOKEN}"

NO_CACHE_HEADERS = {
    "User-Agent": "GitTrack-Notifier",
    "Accept": "application/json",
    "Cache-Control": "no-cache",
    "Pragma": "no-cache",
}

IST = datetime.timezone(datetime.timedelta(hours=5, minutes=30))
UTC = datetime.timezone.utc
TEST_MODE = os.environ.get("TEST_MODE", "normal").strip().lower()
PUSH_BURST_WINDOW_SEC = 15 * 60  # 15 minutes

REALTIME_PUSHES_QUERY = """
query($login: String!) {
  user(login: $login) {
    repositories(first: 3, ownerAffiliations: [OWNER], orderBy: {field: PUSHED_AT, direction: DESC}) {
      nodes {
        name
        pushedAt
        defaultBranchRef {
          target {
            ... on Commit {
              oid
              history(first: 5) {
                nodes {
                  oid
                  committedDate
                }
              }
            }
          }
        }
      }
    }
  }
}
"""

CONTRIBUTIONS_QUERY = """
query($login: String!) {
  user(login: $login) {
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
}
"""


def parse_iso_ts(iso_str: str | None) -> int | None:
    if not iso_str:
        return None
    try:
        dt = datetime.datetime.fromisoformat(iso_str.replace("Z", "+00:00"))
        return int(dt.timestamp())
    except Exception:
        return None


def gh_graphql(query: str, variables: dict) -> dict | None:
    if not GH_TOKEN:
        return None
    try:
        resp = requests.post(
            GH_GRAPHQL_URL,
            json={"query": query, "variables": variables},
            headers=GH_HEADERS,
            timeout=15,
        )
        if resp.status_code != 200:
            print(f"  [WARN] GitHub GraphQL HTTP {resp.status_code}")
            return None
        payload = resp.json()
        if payload.get("errors") and not (payload.get("data") or {}).get("user"):
            print(f"  [WARN] GitHub GraphQL errors: {payload['errors'][0].get('message')}")
            return None
        return payload.get("data")
    except Exception as exc:
        print(f"  [WARN] GitHub GraphQL failed: {exc}")
        return None


def send_push(
    token: str,
    title: str,
    body: str,
    alert_type: str,
    target_tab: str,
    user_ref,
) -> bool:
    channel_id = (
        "gittrack_streak_guard"
        if alert_type == "streak_guard"
        else "gittrack_friend_alerts"
    )
    accent = "#FDBA74" if alert_type == "streak_guard" else "#39FF88"

    msg = messaging.Message(
        token=token,
        notification=messaging.Notification(title=title, body=body),
        data={
            "type": alert_type,
            "target_tab": target_tab,
            "title": title,
            "body": body,
        },
        android=messaging.AndroidConfig(
            priority="high",
            notification=messaging.AndroidNotification(
                channel_id=channel_id,
                color=accent,
            ),
        ),
    )
    try:
        msg_id = messaging.send(msg)
        print(f"  [SENT] ({alert_type}) {title} — {body} | id={msg_id}")
        return True
    except messaging.UnregisteredError:
        print("  [ERROR] Stale FCM token detected; clearing from Firestore.")
        user_ref.update({"fcmToken": firestore.DELETE_FIELD})
        return False
    except Exception as exc:
        print(f"  [ERROR] FCM send failed: {exc}")
        return False


def fetch_contributions(username: str) -> list[dict]:
    # 1. Official GitHub GraphQL fast path
    data = gh_graphql(CONTRIBUTIONS_QUERY, {"login": username})
    user = (data or {}).get("user")
    if user:
        weeks = (
            (user.get("contributionsCollection") or {})
            .get("contributionCalendar", {})
            .get("weeks", [])
        )
        days = []
        for week in weeks:
            for d in week.get("contributionDays", []):
                if d.get("date"):
                    days.append(
                        {
                            "date": d["date"],
                            "count": int(d.get("contributionCount", 0)),
                        }
                    )
        if days:
            days.sort(key=lambda x: x["date"])
            return days

    # 2. Automatic fallback to Jogruber
    try:
        resp = requests.get(
            f"https://github-contributions-api.jogruber.de/v4/{username}?y=last",
            headers=NO_CACHE_HEADERS,
            timeout=15,
        )
        if resp.status_code != 200:
            print(f"  [WARN] Jogruber HTTP {resp.status_code} for @{username}")
            return []
        return resp.json().get("contributions", [])
    except Exception as exc:
        print(f"  [WARN] Jogruber request failed for @{username}: {exc}")
        return []


def compute_active_streak(contributions: list[dict]) -> int:
    if not contributions:
        return 0
    idx = len(contributions) - 1
    if contributions[idx].get("count", 0) == 0:
        idx -= 1
    streak = 0
    while idx >= 0 and contributions[idx].get("count", 0) > 0:
        streak += 1
        idx -= 1
    return streak


def fetch_realtime_pushes_graphql(username: str) -> list[dict] | None:
    data = gh_graphql(REALTIME_PUSHES_QUERY, {"login": username})
    user = (data or {}).get("user")
    if not user:
        return None

    nodes = (user.get("repositories") or {}).get("nodes") or []
    pushes = []
    for repo in nodes:
        if not repo:
            continue
        repo_name = (repo.get("name") or "").strip()
        pushed_ts = parse_iso_ts(repo.get("pushedAt"))
        if not repo_name or not pushed_ts:
            continue

        target = (repo.get("defaultBranchRef") or {}).get("target") or {}
        latest_sha = target.get("oid")
        history_nodes = (target.get("history") or {}).get("nodes") or []

        commit_count = 1
        if history_nodes:
            first_ts = parse_iso_ts(history_nodes[0].get("committedDate"))
            if first_ts and abs(pushed_ts - first_ts) <= PUSH_BURST_WINDOW_SEC:
                burst = sum(
                    1
                    for c in history_nodes
                    if (c_ts := parse_iso_ts(c.get("committedDate"))) is not None
                    and abs(first_ts - c_ts) <= PUSH_BURST_WINDOW_SEC
                )
                commit_count = max(1, burst)
                if history_nodes[0].get("oid"):
                    latest_sha = history_nodes[0]["oid"]

        pushes.append(
            {
                "repo": repo_name,
                "full_name": f"{username}/{repo_name}",
                "pushed_ts": pushed_ts,
                "sha": latest_sha,
                "commit_count": commit_count,
            }
        )

    pushes.sort(key=lambda item: item["pushed_ts"], reverse=True)
    return pushes


def fetch_realtime_pushes_rest(username: str) -> list[dict]:
    try:
        resp = requests.get(
            f"https://api.github.com/users/{username}/repos?per_page=3&sort=pushed&type=owner",
            headers=GH_HEADERS,
            timeout=12,
        )
        if resp.status_code != 200:
            print(f"  [FRIENDS] Repos REST HTTP {resp.status_code} for @{username}")
            return []
        repos = resp.json()
    except Exception as exc:
        print(f"  [FRIENDS] Repos REST error for @{username}: {exc}")
        return []

    pushes = []
    for repo in repos:
        repo_name = (repo.get("name") or "").strip()
        pushed_ts = parse_iso_ts(repo.get("pushed_at"))
        if not repo_name or not pushed_ts:
            continue
        pushes.append(
            {
                "repo": repo_name,
                "full_name": repo.get("full_name") or f"{username}/{repo_name}",
                "pushed_ts": pushed_ts,
                "sha": None,
                "commit_count": None,
            }
        )

    pushes.sort(key=lambda item: item["pushed_ts"], reverse=True)
    return pushes


def hydrate_rest_push_details(push: dict) -> dict:
    """When REST fallback detects a brand-new push, fetch latest commit SHA and burst count."""
    if push.get("sha") and push.get("commit_count"):
        return push
    try:
        resp = requests.get(
            f"https://api.github.com/repos/{push['full_name']}/commits?per_page=5",
            headers=GH_HEADERS,
            timeout=12,
        )
        if resp.status_code != 200:
            push["commit_count"] = 1
            return push
        commits = resp.json()
        if not commits:
            push["commit_count"] = 1
            return push

        push["sha"] = commits[0].get("sha")
        first_ts = parse_iso_ts(
            ((commits[0].get("commit") or {}).get("committer") or {}).get("date")
        )
        if first_ts and abs(push["pushed_ts"] - first_ts) <= PUSH_BURST_WINDOW_SEC:
            burst = 0
            for c in commits:
                c_ts = parse_iso_ts(
                    ((c.get("commit") or {}).get("committer") or {}).get("date")
                )
                if c_ts and abs(first_ts - c_ts) <= PUSH_BURST_WINDOW_SEC:
                    burst += 1
            push["commit_count"] = max(1, burst)
        else:
            push["commit_count"] = 1
    except Exception:
        push["commit_count"] = 1
    return push


def check_friend_events(user_doc, token: str):
    tracked_ref = user_doc.reference.collection("tracked_developers")
    devs = list(tracked_ref.stream())
    if not devs:
        print("  [FRIENDS] Skip: no tracked developers.")
        return

    for dev_doc in devs:
        dev = dev_doc.to_dict() or {}
        username = (dev.get("username") or "").strip()
        if not username:
            continue
        if dev.get("isMuted", False):
            print(f"  [FRIENDS] Skip @{username}: muted.")
            continue

        firestore_updates = {}
        last_push_ts = dev.get("lastNotifiedPushTs")
        last_push_repo = (dev.get("lastNotifiedPushRepo") or "").lower()
        notified_shas = list(dev.get("notifiedCommitShas") or [])
        sent_realtime_push = False

        # -----------------------------------------------------------------
        # 1. REAL-TIME REPO PUSH CHECK (GraphQL -> REST fallback)
        # -----------------------------------------------------------------
        pushes = fetch_realtime_pushes_graphql(username)
        if pushes is None:
            pushes = fetch_realtime_pushes_rest(username)

        if pushes:
            newest_push = pushes[0]
            if last_push_ts is None:
                # First run after upgrade: save baseline silently (no old spam)
                firestore_updates["lastNotifiedPushTs"] = newest_push["pushed_ts"]
                firestore_updates["lastNotifiedPushRepo"] = newest_push["repo"]
                if newest_push.get("sha"):
                    notified_shas = (notified_shas + [newest_push["sha"]])[-15:]
                    firestore_updates["notifiedCommitShas"] = notified_shas
                last_push_ts = newest_push["pushed_ts"]
                last_push_repo = newest_push["repo"].lower()
                print(
                    f"  [FRIENDS] Realtime baseline saved for @{username} "
                    f"({newest_push['repo']} @ {newest_push['pushed_ts']})."
                )
            elif newest_push["pushed_ts"] > int(last_push_ts):
                newest_push = hydrate_rest_push_details(newest_push)
                sha = newest_push.get("sha")
                if sha and sha in notified_shas:
                    firestore_updates["lastNotifiedPushTs"] = newest_push["pushed_ts"]
                else:
                    commits = int(newest_push.get("commit_count") or 1)
                    word = "commit" if commits == 1 else "commits"
                    title = f"@{username} pushed code"
                    body = f"Pushed {commits} {word} to {newest_push['repo']}"
                    sent = send_push(
                        token, title, body, "friend_alert", "home", user_doc.reference
                    )
                    if sent:
                        sent_realtime_push = True
                        last_push_ts = newest_push["pushed_ts"]
                        last_push_repo = newest_push["repo"].lower()
                        firestore_updates["lastNotifiedPushTs"] = last_push_ts
                        firestore_updates["lastNotifiedPushRepo"] = newest_push["repo"]
                        # Record SHAs from all freshly pushed repos to prevent duplicate /events/public alerts
                        for p in pushes:
                            if p.get("sha") and p["sha"] not in notified_shas:
                                notified_shas.append(p["sha"])
                        notified_shas = notified_shas[-15:]
                        firestore_updates["notifiedCommitShas"] = notified_shas

        # -----------------------------------------------------------------
        # 2. PUBLIC EVENTS CHECK (PRs, new repos, external/org pushes)
        # -----------------------------------------------------------------
        try:
            resp = requests.get(
                f"https://api.github.com/users/{username}/events/public?per_page=10",
                headers=GH_HEADERS,
                timeout=12,
            )
            events = resp.json() if resp.status_code == 200 else []
            if resp.status_code != 200:
                print(f"  [FRIENDS] Events HTTP {resp.status_code} for @{username}")
        except Exception as exc:
            print(f"  [FRIENDS] Events network error for @{username}: {exc}")
            events = []

        if events:
            last_seen_id = dev.get("lastNotifiedEventId")
            newest_id = events[0].get("id")

            if not last_seen_id:
                firestore_updates["lastNotifiedEventId"] = newest_id
                print(f"  [FRIENDS] Events baseline saved for @{username} (event {newest_id}).")
            elif newest_id != last_seen_id:
                matched_payload = None
                for ev in events:
                    ev_id = ev.get("id")
                    if ev_id == last_seen_id:
                        break

                    ev_type = ev.get("type")
                    repo = ev.get("repo", {}).get("name", "").split("/")[-1]
                    ev_ts = parse_iso_ts(ev.get("created_at"))

                    if ev_type == "PushEvent":
                        head_sha = (ev.get("payload") or {}).get("head")
                        already_notified_realtime = (
                            (head_sha and head_sha in notified_shas)
                            or (
                                last_push_ts is not None
                                and ev_ts is not None
                                and repo.lower() == last_push_repo
                                and ev_ts <= int(last_push_ts) + PUSH_BURST_WINDOW_SEC
                            )
                        )
                        if already_notified_realtime or sent_realtime_push:
                            continue

                        commits = (
                            ev.get("payload", {}).get("size")
                            or len(ev.get("payload", {}).get("commits", []))
                            or 1
                        )
                        word = "commit" if commits == 1 else "commits"
                        matched_payload = (
                            f"@{username} pushed code",
                            f"Pushed {commits} {word} to {repo}",
                        )
                        break

                    elif ev_type == "PullRequestEvent":
                        action = ev.get("payload", {}).get("action", "opened")
                        if action in ("opened", "closed"):
                            matched_payload = (
                                f"@{username} {action} a PR",
                                f"Pull request {action} on {repo}",
                            )
                            break

                    elif ev_type == "CreateEvent":
                        if ev.get("payload", {}).get("ref_type") == "repository":
                            matched_payload = (
                                f"@{username} created a new repo",
                                f"New repository: {repo}",
                            )
                            break

                if matched_payload:
                    title, body = matched_payload
                    sent = send_push(
                        token, title, body, "friend_alert", "home", user_doc.reference
                    )
                    if sent and newest_id:
                        firestore_updates["lastNotifiedEventId"] = newest_id
                else:
                    if newest_id:
                        firestore_updates["lastNotifiedEventId"] = newest_id
                    if not sent_realtime_push:
                        print(f"  [FRIENDS] No new actionable events for @{username}; cursor synced.")
            elif not sent_realtime_push:
                print(f"  [FRIENDS] No new activity for @{username}.")

        if firestore_updates:
            dev_doc.reference.set(firestore_updates, merge=True)


def check_streak_guard(user_doc, user_data: dict, token: str, force: bool = False):
    now_ist = datetime.datetime.now(IST)
    today_ist = now_ist.strftime("%Y-%m-%d")

    if not force:
        if not (20 <= now_ist.hour <= 23):
            print(
                f"  [STREAK] Skip: current IST time is {now_ist.strftime('%H:%M')} (window: 20:00–23:59 IST)."
            )
            return
        if user_data.get("lastStreakAlertDate") == today_ist:
            print(f"  [STREAK] Skip: already alerted today ({today_ist}).")
            return

    handle = (user_data.get("githubHandle") or "").strip()
    if not handle:
        print("  [STREAK] Skip: no githubHandle linked.")
        return

    contributions = fetch_contributions(handle)
    if not contributions:
        return

    today_utc = datetime.datetime.now(UTC).strftime("%Y-%m-%d")
    today_entry = next(
        (d for d in contributions if d.get("date") == today_utc),
        contributions[-1],
    )
    today_count = today_entry.get("count", 0)

    if not force and today_count > 0:
        print(f"  [STREAK] Skip: @{handle} already has {today_count} commit(s) today.")
        return

    active_streak = compute_active_streak(contributions)
    if active_streak > 0:
        body = (
            f"Your {active_streak}-day streak is at risk! "
            f"Push a commit for @{handle} before midnight."
        )
    else:
        body = f"No commits detected today for @{handle}. Push code to start a new streak."

    sent = send_push(
        token,
        "Protect your GitHub streak!",
        body,
        "streak_guard",
        "streaks",
        user_doc.reference,
    )
    if sent and not force:
        user_doc.reference.set({"lastStreakAlertDate": today_ist}, merge=True)


def check_weekly_digest(user_doc, user_data: dict, token: str, force: bool = False):
    now_ist = datetime.datetime.now(IST)
    today_ist = now_ist.strftime("%Y-%m-%d")

    if not force:
        # Sunday (weekday == 6) from 9:00 AM IST onward
        if now_ist.weekday() != 6 or now_ist.hour < 9:
            print(
                f"  [WEEKLY] Skip: {now_ist.strftime('%A %H:%M IST')} (triggers Sunday >= 09:00 IST)."
            )
            return
        if user_data.get("lastWeeklyDigestDate") == today_ist:
            print(f"  [WEEKLY] Skip: already sent Sunday digest ({today_ist}).")
            return

    handle = (user_data.get("githubHandle") or "").strip()
    if not handle:
        print("  [WEEKLY] Skip: no githubHandle linked.")
        return

    tracked_handles = [
        (d.to_dict() or {}).get("username", "").strip()
        for d in user_doc.reference.collection("tracked_developers").stream()
    ]
    all_handles = []
    for h in [handle] + tracked_handles:
        if h and not any(existing.lower() == h.lower() for existing in all_handles):
            all_handles.append(h)

    scores = []
    for h in all_handles:
        contribs = fetch_contributions(h)
        weekly_commits = sum(d.get("count", 0) for d in contribs[-7:])
        scores.append((h, weekly_commits))

    scores.sort(key=lambda item: item[1], reverse=True)
    user_rank = next(
        (i + 1 for i, (u, _) in enumerate(scores) if u.lower() == handle.lower()),
        1,
    )
    user_commits = next(
        (c for u, c in scores if u.lower() == handle.lower()),
        0,
    )
    leader, leader_commits = scores[0]

    if leader.lower() == handle.lower():
        body = f"You finished #1 this week with {user_commits} commits!"
    else:
        body = (
            f"You ranked #{user_rank}/{len(scores)} with {user_commits} commits. "
            f"@{leader} leads with {leader_commits}."
        )

    sent = send_push(
        token,
        "Weekly Leaderboard Digest",
        body,
        "weekly_digest",
        "ranks",
        user_doc.reference,
    )
    if sent and not force:
        user_doc.reference.set({"lastWeeklyDigestDate": today_ist}, merge=True)


def main():
    now_ist = datetime.datetime.now(IST)
    print(f"=== GitTrack Notifier | {now_ist.strftime('%Y-%m-%d %H:%M IST')} | mode={TEST_MODE} ===")

    users = list(db.collection("users").stream())
    print(f"Found {len(users)} user document(s) in Firestore.")

    for user_doc in users:
        data = user_doc.to_dict() or {}
        handle = data.get("githubHandle", "(unlinked)")
        token = data.get("fcmToken")
        print(f"\nUser {user_doc.id} (@{handle}):")

        if not token:
            print("  [SKIP] No fcmToken stored in Firestore.")
            continue

        if TEST_MODE == "test_ping":
            send_push(
                token,
                "GitTrack FCM Connected",
                f"Live push pipeline verified for @{handle}.",
                "friend_alert",
                "home",
                user_doc.reference,
            )
            continue

        if TEST_MODE == "force_streak_guard":
            check_streak_guard(user_doc, data, token, force=True)
            continue

        if TEST_MODE == "force_weekly_digest":
            check_weekly_digest(user_doc, data, token, force=True)
            continue

        # Normal scheduled run
        if data.get("fcm_friend_alerts", True):
            check_friend_events(user_doc, token)
        else:
            print("  [FRIENDS] Paused by user.")

        if data.get("fcm_streak_guard", True):
            check_streak_guard(user_doc, data, token, force=False)
        else:
            print("  [STREAK] Paused by user.")

        if data.get("fcm_weekly_digest", False):
            check_weekly_digest(user_doc, data, token, force=False)
        else:
            print("  [WEEKLY] Paused by user.")


if __name__ == "__main__":
    main()