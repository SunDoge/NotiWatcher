// Confirm the package and wording against a real order notification.
/**
 * @param {import("./notiwatcher").NotiWatcherNotification} notification
 * @param {import("./notiwatcher").ForwardContext} context
 * @returns {import("./notiwatcher").ForwardRequest | null}
 */
function forward(notification, { destination, timestamp, eventId, sha256, hmacSha256 }) {
  if (notification.packageName !== "com.xingin.xhs") return null;
  if (!`${notification.title}\n${notification.text}`.includes("有人下单")) return null;

  if (destination === "airpost") {
    return {
      body: JSON.stringify({
        title: notification.title || "小红书",
        body: notification.text || notification.title || "新通知",
        tags: ["NotiWatcher", "小红书"],
      }),
    };
  }

  const body = JSON.stringify({
    eventId,
    title: notification.title,
    content: notification.text,
    postedAt: notification.postedAt,
    avatar: notification.avatarBase64 ?? null,
  });
  const input = [timestamp, eventId, sha256(body)].join("\n");
  return {
    body,
    headers: {
      "X-Timestamp": timestamp,
      "X-Event-Id": eventId,
      "X-Signature": hmacSha256(input),
    },
  };
}
