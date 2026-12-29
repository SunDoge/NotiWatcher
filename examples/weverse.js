// Forward notifications posted by Weverse.
/**
 * @param {import("./notiwatcher").NotiWatcherNotification} notification
 * @param {import("./notiwatcher").ForwardContext} context
 * @returns {import("./notiwatcher").ForwardRequest | null}
 */
function forward(notification, { timestamp, eventId, sha256, hmacSha256 }) {
  if (notification.packageName !== "co.benx.weverse") return null;

  const body = JSON.stringify({
    eventId,
    packageName: notification.packageName,
    title: notification.title,
    content: notification.text,
    postedAt: notification.postedAt,
  });

  return {
    body,
    headers: {
      "X-Timestamp": timestamp,
      "X-Event-Id": eventId,
      "X-Signature": hmacSha256([timestamp, eventId, sha256(body)].join("\n")),
    },
  };
}
