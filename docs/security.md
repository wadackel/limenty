# Security design

What this app holds, where it puts it, and what it deliberately refuses to record. This is a design
document; for reporting a vulnerability see [`SECURITY.md`](../SECURITY.md).

## Threat model

The app is a terminal on a phone that connects to machines its owner controls. The realistic
concerns, in order:

1. **A lost or stolen device.** Someone with the handset should not be able to read stored
   passwords out of it.
2. **A leak through diagnostics.** A crash report or a `logcat` capture is shared far more casually
   than a password is, and both outlive the moment.
3. **A machine-in-the-middle.** The whole point of SSH host keys, and the case where a wrong
   decision is silent.
4. **Hostile remote output.** Whatever the far end writes to the terminal is parsed here, and a
   `cat` of one crafted file is enough to write it. The classic terminal risks apply, and the
   graphics protocol adds a larger surface — see "Remote output" below.

Out of scope for V1: defending against a rooted device with an attacker present.

Someone who holds the unlocked phone is covered by the app lock (below), not by the credential
storage: kept passwords and what a session shows are behind the device's own authentication.

## Credential storage

A kept password is encrypted with a fresh AES-256-GCM data key, and that key is wrapped with an
RSA-2048 key that is generated in, and never leaves, the Android Keystore. The wrapped key, the
12-byte IV and the ciphertext sit together in shared preferences (`v2:` plus base64); the RSA
private key does not, which is what makes them useless on their own.

- The RSA key is bound to the device's screen lock: `setUserAuthenticationRequired(true)` with a
  60-second window (`CredentialStore.WINDOW_SECONDS`), for a strong biometric or the screen lock
  credential, and it survives a new fingerprint being enrolled. It can only decrypt.
- Wrapping needs no authentication, because the public half is rebuilt in software. A password that
  signed in is kept at any time; opening what is kept needs the device to have authenticated in the
  last 60 seconds, or the app's own prompt (see "App lock").
- Wrapping is asymmetric because a symmetric key bound to authentication could not encrypt without
  the user authenticating, and a password has to be keepable at the moment it signs in. RSA only
  carries a short payload, so each password has its own data key and only the data key is wrapped.
- A fresh data key and IV per password. Reusing a nonce under GCM would reveal that two hosts share
  a password.
- `android:allowBackup="false"` in the manifest, so nothing reaches a cloud backup where the
  Keystore key would not follow it.
- Deleting a host deletes its credential.
- A password is stored only after it has signed in. It is typed at the connection prompt, never in
  the host form, so a typo is not kept. A host set to ask every time stores nothing.
- A device with no secure screen lock keeps nothing: there is nothing to bind a key to. A password
  that signed in there is simply not kept, and says nothing about it.
- If the screen lock is removed or the key is gone, every kept password is deleted, the hosts that
  had one are remembered, and the prompt for such a host says why it asks. The mark goes away when
  a password is typed and signs in, or the host is forgotten.
- The format before the app lock (AES key, no authentication) is deleted once, at the first start
  after the update, and each host asks once. Nothing about that is marked as lost.
- No screen decrypts a stored password to show it: the edit form only asks whether one is stored,
  without decrypting it, and offers `Forget`.
- A password that cannot be read, or is absent, leads to the prompt before anything is dialled.
  No login is ever attempted with an empty password, since each one is a failed login on the
  server; `ConnectionConfig` refuses to be built with one. A stored password the server rejects
  is forgotten, so the next connection asks instead of failing the same login again.
- Saving a host forgets its stored password when the hostname, username or port changed, when it
  was switched to ask every time, or when `Forget` was pressed. The repository enforces this, not
  only the form.

`CredentialStoreTest` asserts the properties rather than the implementation: the stored form
contains neither the password nor its base64, two hosts with the same password produce different
ciphertext, a tampered payload fails to decrypt rather than returning something wrong, keeping needs
no authentication while opening does, and removing the screen lock deletes what was kept.

## App lock

Limenty is locked when it starts, after it has been in the background for the time chosen under
Settings, Security, Lock after (5 minutes unless changed; `Immediately` to 1 hour), and whenever the
phone's screen turns off. A device with no secure screen lock is never locked.

- While locked, the host list shows names, addresses and uptime but draws every session preview as
  redacted bars (the same bars for a host every time, derived from its id, never from the session).
  The preview content is not read while locked. The terminal composes neither its view nor its key
  bar, so nothing typed can reach the session, and the keyboard is closed.
- Settings, the host form and the editors that are open when the app locks stay where they are, and
  take no input until it is unlocked: a cover takes every touch, they are removed from the screen
  reader and from keyboard focus (also while they slide out after a cancel), and the dialogs and
  sheets they raise, which are windows of their own, draw nothing while locked.
  A press on a covered screen or on a locked terminal asks nothing: the sheet comes back with the
  next return to the app.
- Every press on the host list asks to unlock first. The prompt is the platform's
  `BiometricPrompt` (strong biometric or the screen lock credential, no `CryptoObject`), so it
  works with whatever the device offers. Cancelling it leaves the app as it was.
- Unlocking opens the key if the device authenticated in the last 60 seconds, which is the case for
  an app opened right after the phone was unlocked; otherwise the prompt asks. Unlocking decrypts all
  kept passwords into memory; locking drops them. This is a decision, not an accident: a lock that
  asked per connection would make the one-tap connect this app is for a two-step one.
- Recents does not show a thumbnail (`setRecentsScreenshotEnabled(false)` from Android 13).
  Screenshots stay allowed, because the owner takes them.
- The app's lock gates what is on screen and what is sent; the Keystore key is what protects a
  password at rest, and it is enforced by the system whether or not the app is the one asking.

### Home-screen shortcuts

A host can be put on the home screen from its menu, and the launcher lists the hosts connected most
recently when the app icon is held. Both are shortcuts the app publishes, and they and the
widget's rows (below) are the only doors into the app that name a host.

- A shortcut carries the host's id and nothing else: no address, user or password is in its intent.
- Its label is the host's display name, and its icon the name's first letter. They are visible on the
  home screen and in the launcher whether or not the app is locked, which is no more than the locked
  host list shows. Renaming a host changes both; deleting one removes it from the recent list and
  leaves a pinned copy where it is, which opens the app to say the host was deleted and connects
  nothing (disabling it would have the launcher answer instead, with its own text). The name stays
  on the home screen until the owner removes the icon; Android gives an app no way to remove it.
- Opening one while locked asks to unlock first, through the same request as any press on the host
  list: nothing is shown or connected before the prompt is answered, and cancelling it connects
  nothing. Right after the phone was unlocked the key's 60-second window answers silently, so such
  a tap connects with no prompt, which is the window working as designed.
- The intent goes to an `<activity-alias>` that is not exported, and `MainActivity` acts on the
  open-host action only when it arrived through that alias. `MainActivity` is exported for the
  launcher, and an explicit intent to it ignores intent filters, so without that check another app
  could make Limenty connect to a saved host. Its extras are read only from an intent that came through
  the alias, because unparcelling a foreign sender's bundle can throw in this process. The intent is ignored when Recents re-delivers it
  after the process died and when the activity is restored from saved state, so only a tap on a
  shortcut or a widget row ever connects.

### Home-screen widget

The widget lists every saved host with its name, its address on the 4×2 size, and whether it is
connected. It is on the home screen whether or not the app is locked, which is what the locked host
list shows too; it never shows a session's screen, title or uptime.

- Pressing a host sends the shortcut's own intent (the alias, the host's id, nothing else), so
  everything above holds for it: the unlock prompt first while locked, and the same rules on the
  receiving side.
- A row in a collection cannot carry a `PendingIntent` of its own, so the list holds one mutable
  template that each row fills with its host's id. The template sets the component and the action,
  which a fill-in cannot replace. The launcher holding it can still add what the template leaves
  unset (other extras, data, categories, flags), but `MainActivity` reads only the host id from it,
  and a flag such as `FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY` only makes the request ignored. So the
  most it can do is open another saved host, as it could by starting that host's shortcut.
- The widget's receiver is not exported. The system delivers the widget's broadcasts with its own
  identity and the refresh button is the app's own `PendingIntent`, so nothing else needs to reach
  it; exported, any app could send it a bundle holding a class this app lacks, which
  `AppWidgetProvider` unparcels, killing the process and every session in it.

What it does not do: hide what is on screen from someone watching while the app is unlocked, or
protect a session that is already connected and open on the server from the machine's other users.

## Host key verification

A key is compared against the stored one for that host and port, by its full SSH wire encoding —
not by fingerprint alone.

- **Unknown host:** the user is shown the fingerprint and decides. Accepting stores it.
- **Known and matching:** the connection proceeds.
- **Known and different:** the connection fails. The user is not asked, because the question is not
  answerable mid-handshake by the person being attacked. There is no "trust anyway" button.
- **Known, but offering only a key type never stored for it:** treated as different, not as unknown.
  Asking would show the first-connection question for a host already trusted, and an impostor would
  need only a different key type to get it. A server that adds a key type keeps working, because the
  client asks for the trusted type first (an RSA key by its `rsa-sha2-*` names as well as
  `ssh-rsa`); one that drops the trusted type has to be deleted and added again.

A stored key belongs to the host and port rather than to a profile. Deleting a profile forgets it
only once no other profile connects to that host and port; forgetting it while another still does
would put the next connection through the unknown-host question again, for a key already checked.

A host found on the network through Bonjour (`_ssh._tcp`) is saved by its service name, and its key
is stored under that name, not under the address the connection dialled. The address is whatever
DHCP gave the machine today and is looked up again at every connection; keying trust on it would
ask about the same key each time the address changed, and would put a different machine that
announced the same name to the same question as a new one. Keyed on the name, a machine announcing
another's name is refused as a changed key, whatever type of key it offers. The first trust of a
LAN host is still a question the user answers, so it is worth comparing the fingerprint on a
network you trust. A LAN host that cannot be found is not dialled at all, so its service name is
never sent to the network's DNS. Discovery logs how many services it sees and the error codes it
meets, never their names or addresses: on a shared network those are other people's machines.

Fingerprints are printed exactly as OpenSSH prints them (`SHA256:` + unpadded base64 of the digest
over the wire encoding), because the user is expected to compare them against `ssh-keygen -lf`
output. `HostKeyDescriptionTest` measures this against checked-in keys and their real `ssh-keygen`
output, so the format is verified against OpenSSH rather than against itself.

The handshake deliberately allows a long deadline while that decision is on screen — a person
reading a fingerprint is slower than a network timeout expects.

## What is never logged

The rule is applied at the point where a value's sensitivity is known, not in the sink:

```kotlin
log.i("connect.start", "host" to config.host, "password" to password.redacted())
// connect.start host=example password=<redacted:8>
```

Filtering inside a sink would mean every new sink has to re-learn the rule. Wrapping at the call
site means a sink cannot leak what it never receives.

Beyond explicit secrets, **text content is never recorded at all**. Keystroke and IME records carry
shapes, lengths and character classes:

```
key.down keyCode=text modifiers=ctrl terminalKey=- codePoint=alnum
commitText len=7 script=hiragana+kanji
```

A key that produces text is reduced to `alnum` / `space` / `other`; a key that cannot spell a
secret — Escape, the arrows, the function row — is logged by name, because those are exactly what a
report needs and none of them can spell a password.

This is not conditional on build type or on whether anyone is attached. The in-memory ring buffer is
written to `files/diagnostics/` on a crash, and `logcat` is retained by the OS and collected into a
bugreport; a rule that only holds while a developer is watching is not a rule.

The consequence for debugging is real and is covered in [`AGENTS.md`](../AGENTS.md): content-level
problems need a side channel, not a louder log.

## Transport

SSHJ with the full BouncyCastle provider installed at position 1, using `DefaultConfig` rather than
`AndroidConfig` — the Android-flavoured configuration offers a key-exchange and host-key set narrow
enough that a current macOS or OpenSSH server will refuse it outright.

Host keys, known-hosts entries and credentials are per host *and port*: the same name on another
port is a different host, because it may well be a different machine.

Every session asks the server to set `LC_TERMINAL=Limenty` and `LC_TERMINAL_VERSION` to the app's
version, as iTerm2 does, so a login script can tell where the login came from. That is all a
server learns about the client beyond what SSH itself carries. A server that refuses the variables
is connected to all the same.

## Remote output

The terminal treats every byte from the remote as untrusted. Two paths deserve spelling out,
because both are places where a later change could loosen a limit without noticing what it held.

**Replies.** A few sequences oblige the terminal to write something back — cursor position
reports, device attributes, kitty graphics acknowledgements — and that reply ends up in the same
SSH stream as the user's keystrokes. Replies wait in a queue of their own, bounded at 1024 and
dropping the oldest, and are sent only when no typed input is pending. The remote can provoke
replies without limit, but they only accumulate while they are produced faster than the link
carries them away — a remote that has stopped reading, or a tight loop of queries over a slow
link — and interactive use never comes near the bound. A program that floods queries can only
knock out replies owed to its own session. A reply must also never carry text the remote chose:
a graphics error is a fixed phrase plus validated integers (`EINVAL:bad value`, never the
offending key), and no reply contains a newline or an escape. Otherwise a crafted sequence would
type into the user's shell.

**Images.** The kitty graphics receiver bounds everything the remote can size:

- one APC string is at most 8192 bytes, and a longer one is dropped with the transfer it belonged to;
- raw images declare their size up front and are refused above 4096 pixels a side before a byte is
  buffered; compressed ones may grow only to the declared size plus deflate's framing, and a PNG to
  the single-image ceiling;
- bytes in flight are charged against the same 64 MiB quota as stored images as they arrive, with
  unplaced images evicted first, so an unfinished transfer cannot hold a second budget on the side;
- a PNG is charged the larger of its decoded size and its byte length, so a one-pixel header does
  not make megabytes cheap;
- the store holds at most 256 images and a screen at most 2048 placements, and a placement is
  clamped to 4096 cells a side so cursor arithmetic cannot wrap.

**Clipboard.** OSC 52 lets the remote copy text to the device clipboard, which is how nvim and
tmux yank across SSH. Only writes are honoured: a request to read the clipboard back is dropped,
since answering it would hand whatever the user last copied to the far end. A write is applied
only while the terminal screen is resumed and the app is unlocked, and is never replayed later, so a session left running in
the background cannot replace the clipboard while the user is in another app. Split screen is the
exception: both apps stay resumed there, so a remote can still write while the other one is in use.
The cost is the one kitty, WezTerm and Alacritty accept by default and xterm does not: printing a
crafted file can replace what is on the clipboard, and what a compromised host put there can then
be pasted into a session on another. One OSC is at most 512 KiB, and a longer one is dropped whole.

**Links.** A link the remote printed leaves the app only when the user long-presses it and taps
Open, so a host cannot open anything by printing. Only `http` and `https` are recognised, and the
intent carries `CATEGORY_BROWSABLE`, which keeps it to activities that declared they may be opened
from a link. The address is read from the cells under the selection when Open is tapped, and only
from cells the screen actually draws: a concealed cell (SGR 8), a cell under an image, and a
scrollback column past the edge of a narrower screen are never part of a link. A backslash ends
one, since a browser reads it as `/`. What this cannot rule out is text coloured to nearly match
the selection highlight; the browser's address bar is the last check. The log records the
address's length only.

Logs record ids, sizes and error codes, never payloads or the remote's own characters.
