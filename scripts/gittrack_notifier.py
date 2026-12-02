import datetime
import os
import requests
import firebase_admin
from firebase_admin import firestore, messaging

firebase_admin.initialize_app(
    options={"projectId": os.environ["GOOGLE_CLOUD_PROJECT"]}
)
db = firestore.client()

GH_HEADERS = {
    "User-Agent": "GitTrack-Notifier",
    "Accept": "application/vnd.github+json",
    "Cache-Control": "no-cache",
}
if os.environ.get("GH_API_TOKEN"):
    GH_HEADERS["Authorization"] = f"Bearer {os.environ['GH_API_TOKEN']}"

NO_CACHE_HEADERS = {
    "User-Agent": "GitTrack-Notifier",
    "Accept": "application/json",
    "Cache-Control": "no-cache",
    "Pragma": "no-cache",
}

IST = datetime.timezone(datetime.timedelta(hours=5, minutes=30))
UTC = datetime.timezone.utc
TEST_MODE = os.environ.get("TEST_MODE", "normal").strip().lower()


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

        try:
            resp = requests.get(
                f"https://api.github.com/users/{username}/events/public?per_page=10",
                headers=GH_HEADERS,
                timeout=12,
            )
        except Exception as exc:
            print(f"  [FRIENDS] Network error for @{username}: {exc}")
            continue

        if resp.status_code != 200:
            print(f"  [FRIENDS] HTTP {resp.status_code} for @{username}")
            continue

        events = resp.json()
        if not events:
            print(f"  [FRIENDS] No public events for @{username}.")
            continue

        last_seen_id = dev.get("lastNotifiedEventId")
        newest_id = events[0].get("id")

        if not last_seen_id:
            dev_doc.reference.set({"lastNotifiedEventId": newest_id}, merge=True)
            print(f"  [FRIENDS] Baseline saved for @{username} (event {newest_id}).")
            continue

        if newest_id == last_seen_id:
            print(f"  [FRIENDS] No new events for @{username}.")
            continue

        matched_payload = None
        for ev in events:
            ev_id = ev.get("id")
            if ev_id == last_seen_id:
                break

            ev_type = ev.get("type")
            repo = ev.get("repo", {}).get("name", "").split("/")[-1]

            if ev_type == "PushEvent":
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
                dev_doc.reference.set({"lastNotifiedEventId": newest_id}, merge=True)
        else:
            print(f"  [FRIENDS] New non-code events for @{username}; advancing cursor.")
            if newest_id:
                dev_doc.reference.set({"lastNotifiedEventId": newest_id}, merge=True)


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