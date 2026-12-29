// Confirm the package and wording against a real order notification.
/**
 * @param {import("./notiwatcher").NotiWatcherNotification} notification
 * @param {import("./notiwatcher").ForwardContext} context
 * @returns {import("./notiwatcher").ForwardRequest | null}
 */
function forward(notification, { timestamp, eventId, sha256, hmacSha256 }) {
  if (notification.packageName !== "com.xingin.xhs") return null;
  if (!`${notification.title}\n${notification.text}`.includes("有人下单")) return null;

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
