// Forward notifications posted by Weverse.
/**
 * @param {import("./notiwatcher").NotiWatcherNotification} notification
 * @param {import("./notiwatcher").ForwardContext} context
 * @returns {import("./notiwatcher").ForwardRequest | null}
 */
function forward(notification, { destination, timestamp, eventId, sha256, hmacSha256 }) {
  if (notification.packageName !== "co.benx.weverse") return null;

  if (destination === "airpost") {
    return {
      body: JSON.stringify({
        title: notification.title || "Weverse",
        body: notification.text || notification.title || "新通知",
        tags: ["NotiWatcher", "Weverse"],
      }),
    };
  }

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
