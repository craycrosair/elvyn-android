# Security and Privacy

Overview for contributors. The control-by-control list is in [SECURITY_MODEL](SECURITY_MODEL.md).

## What leaves the device

Only model downloads that the user starts. There is no analytics, telemetry, cloud inference or crash upload. This follows from the code; it has **not** been confirmed by packet capture.

- `OfflineNetworkGate` is the only class that opens a connection. Only `ModelStorageManager` receives it.
- Strict Offline Mode is on by default. A download needs a short-lived consent token bound to one host. HTTPS only, and redirects are limited to an allowlist.
- Pictures that Coco makes are kept in the encrypted database. They leave it only by Share or Save. A shared copy lies unencrypted in the cache of the app until the next start; a saved one is among the photos of the phone, where other apps can see it.
- A download goes on in the background until it is finished or cancelled. Every new connection for it gets a pass of its own for the host the user agreed to, which ends with the attempt. The request, with its full address, is kept in the encrypted database until then.
- The job and the service that keep a transfer going do not open connections. Nothing else runs in them.
- The notification shows the name of the model, and only a general text on a locked screen.
- The service that lets a reply finish opens no connection, and its notifications hold neither the question nor the reply (ADR-033).
- The microphone is used only while the user speaks a message, by Android's on-phone recogniser. Replies are read only by voices that need no network (ADR-036), or by Coco's own voice inside the app (ADR-050). The sound is not stored.
- `INTERNET` stays in the manifest because Android cannot revoke it at runtime (LIM-005).

## Data at rest

| Data | Protection |
|---|---|
| Chats, memories, documents, settings | SQLCipher with a random 256-bit key |
| Photos in chats | In the same database, as small copies without place, time or camera name. Coco Pocket AI has no camera or gallery permission (ADR-035) |
| What texts mean, for search | Rows in the encrypted database, deleted with their text (ADR-039) |
| What a model has read of a chat | Files encrypted with keys from the database, deleted with the chat (ADR-038) |
| That key | Wrapped by a non-exportable Android Keystore AES-GCM key, stored in private preferences |
| Exports (`.elvx`) | PBKDF2-HMAC-SHA256 plus AES-256-GCM, passphrase chosen by the user |
| Models | App-private storage, not encrypted by the app |
| Android backup and device transfer | Disabled and excluded |

If the Keystore key or its envelope is lost, the database cannot be recovered except from an export. Since AUD-005 the app stops with an error rather than silently replacing the key.

## Other apps and other people

Other apps can put text, a photo or a document into the message field, never send it, and never point Coco Pocket AI at its own files. The optional app lock keeps out someone who holds the unlocked phone; it adds nothing to the encryption (ADR-037).

## Untrusted input

Model output, documents, memories, tool results and GGUF files are untrusted. Tool arguments are checked against a strict schema, and `ToolPolicyExecutor` requires approval for destructive tools. There is no shell, raw SQL or free filesystem tool.

**Prompt fencing is not a security boundary.** Untrusted text can no longer create chat-template control tokens (AUD-003), but a model may still follow instructions it reads in it. The boundary is tool policy in Kotlin.

## Deletion

Factory reset closes the database, wipes app-owned storage and destroys the key. Flash wear-levelling means no forensic guarantee (LIM-006). It has not been tested on a device; see AUD-015.

## Open issues

None from the audit. All fixes still need a run on the phone, see [NEXT_WORK](NEXT_WORK.md).
