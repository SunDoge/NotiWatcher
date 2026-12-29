export interface NotiWatcherNotification {
  /** The Android notification key. Updated notifications may reuse this key. */
  readonly key: string;
  readonly packageName: string;
  readonly title: string;
  readonly text: string;
  /** Notification post time, in milliseconds since the Unix epoch. */
  readonly postedAt: number;
  /** PNG encoded as Base64, when the notification provides a supported avatar. */
  readonly avatarBase64?: string | null;
}

export interface ForwardContext {
  /** Airpost attaches its own Authorization header outside JavaScript. */
  readonly destination: "worker" | "airpost";
  /** Current Unix time in seconds, as a decimal string. */
  readonly timestamp: string;
  readonly eventId: string;
  /** SHA-256 of the UTF-8 input, as lowercase hexadecimal. */
  sha256(value: string): string;
  /** Worker only. HMAC-SHA256 of the UTF-8 input, as lowercase hexadecimal. */
  hmacSha256(value: string): string;
}

export interface ForwardRequest {
  /** The exact JSON string to send after signing. */
  body: string;
  /** Custom Worker headers. Airpost sets its own headers. */
  headers?: Record<string, string>;
}
