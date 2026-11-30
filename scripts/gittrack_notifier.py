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
}
if os.environ.get("GH_API_TOKEN"):
    GH_HEADERS["Authorization"] = f"Bearer {os.environ['GH_API_TOKEN']}"

IST = datetime.timezone(datetime.timedelta(hours=5, minutes=30))


def send_push(token: str, title: str, body: str, alert_type: str, target_tab: str, user_ref):
    msg = messaging.Message(
        token=token,
        notification=messaging.Notification(title=title, body=body),
        data={"type": alert_type, "target_tab": target_tab, "title": title, "body": body},
        android=messaging.AndroidConfig(
            priority="high",
            notification=messaging.AndroidNotification(
                channel_id="gittrack_streak_guard" if alert_type == "streak_guard" else "gittrack_friend_alerts",
                color="#FDBA74" if alert_type == "streak_guard" else "#39FF88",
            ),
        ),
    )
    try:
        messaging.send(msg)
        print(f"Sent [{alert_type}] -> {title}: {body}")
    except messaging.UnregisteredError:
        print("Stale token detected, clearing from Firestore.")
        user_ref.update({"fcmToken": firestore.DELETE_FIELD})
    except Exception as exc:
        print(f"FCM send error: {exc}")


def check_friend_events(user_doc, token: str):
    tracked_ref = user_doc.reference.collection("tracked_developers")
    for dev_doc in tracked_ref.stream():
        dev = dev_doc.to_dict() or {}
        username = dev.get("username")
        if not username or dev.get("isMuted", False):
            continue

        resp = requests.get(
            f"https://api.github.com/users/{username}/events/public?per_page=5",
            headers=GH_HEADERS,
            timeout=12,
        )
        if resp.status_code != 200:
            continue

        events = resp.json()
        if not events:
            continue

        last_seen_id = dev.get("lastNotifiedEventId")
        newest_id = events[0].get("id")

        # First-time baseline: store latest ID without spamming old commits
        if not last_seen_id:
            dev_doc.reference.set({"lastNotifiedEventId": newest_id}, merge=True)
            continue

        for ev in events:
            ev_id = ev.get("id")
            if ev_id == last_seen_id:
                break

            ev_type = ev.get("type")
            repo = ev.get("repo", {}).get("name", "").split("/")[-1]

            if ev_type == "PushEvent":
                commits = ev.get("payload", {}).get("size") or len(ev.get("payload", {}).get("commits", [])) or 1
                word = "commit" if commits == 1 else "commits"
                send_push(
                    token,
                    f"@{username} pushed code",
                    f"Pushed {commits} {word} to {repo}",
                    "friend_alert",
                    "home",
                    user_doc.reference,
                )
                break
            elif ev_type == "PullRequestEvent":
                action = ev.get("payload", {}).get("action", "opened")
                if action in ("opened", "closed"):
                    send_push(
                        token,
                        f"@{username} {action} a PR",
                        f"Pull request {action} on {repo}",
                        "friend_alert",
                        "home",
                        user_doc.reference,
                    )
                    break

        if newest_id and newest_id != last_seen_id:
            dev_doc.reference.set({"lastNotifiedEventId": newest_id}, merge=True)


def check_streak_guard(user_doc, user_data: dict, token: str):
    now_ist = datetime.datetime.now(IST)
    # Trigger once per evening between 8:00 PM and 11:30 PM IST
    if not (20 <= now_ist.hour <= 23):
        return

    today_str = now_ist.strftime("%Y-%m-%d")
    if user_data.get("lastStreakAlertDate") == today_str:
        return

    handle = user_data.get("githubHandle", "").strip()
    if not handle:
        return

    resp = requests.get(
        f"https://github-contributions-api.jogruber.de/v4/{handle}?y=last",
        timeout=12,
    )
    if resp.status_code != 200:
        return

    contributions = resp.json().get("contributions", [])
    today_entry = next((d for d in contributions if d.get("date") == today_str), None)
    if today_entry and today_entry.get("count", 0) == 0:
        send_push(
            token,
            "Protect your GitHub streak!",
            f"No commits detected today for @{handle}. Push before midnight to keep your streak alive.",
            "streak_guard",
            "streaks",
            user_doc.reference,
        )
        user_doc.reference.set({"lastStreakAlertDate": today_str}, merge=True)


def main():
    for user_doc in db.collection("users").stream():
        data = user_doc.to_dict() or {}
        token = data.get("fcmToken")
        if not token:
            continue

        if data.get("fcm_friend_alerts", True):
            check_friend_events(user_doc, token)

        if data.get("fcm_streak_guard", True):
            check_streak_guard(user_doc, data, token)


if __name__ == "__main__":
    main()