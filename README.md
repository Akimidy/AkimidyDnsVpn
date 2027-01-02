# Akimidy DNS VPN  (V2Ray over a DNSTT tunnel)

The APK builds in GitHub Actions, but the tunnel still needs to be tested on a real phone and against a configured DNSTT/V2Ray server.

## How it works
phone traffic -> VPN interface -> tun2socks (hev-socks5-tunnel, inside the app) -> Xray SOCKS (127.0.0.1:10808)
-> Xray outbound (VLESS/VMess/Trojan over plain WebSocket) -> dnstt-client on 127.0.0.1:7000 -> DNS resolver -> your server.
Your server's multiplexer sends the WebSocket paths /vless, /vmess, /trojan to V2Ray.
The app's DNSTT forwarding target address/port fields describe the TCP destination
configured on your DNSTT server (often a local V2Ray multiplexer). They do not change
the local DNSTT bridge; configure the server to forward to the same address and port
entered in the app.

## What the app does
- Starts dnstt-client and Xray as child processes (they are shipped as libdnstt.so and libxray.so and launched from the app's native library folder).
- Every 15 s sends a tiny request through the whole chain (keeps the tunnel active, detects stalls).
- After 3 failed checks, restarts the tunnel on the next resolver. Remembers the last resolver that worked.
- Restarts everything when an engine process dies or the phone's network changes (Wi-Fi <-> mobile data).
- 5 restarts within 2 minutes -> waits 30 s.
- The app bypasses its own VPN (so the DNS tunnel does not loop). DNS and IPv6 from other apps are forced into the tunnel (no leak).
- Xray timeouts are set for a slow DNS tunnel (handshake 12 s, half-close 5/30 s, idle 600 s) and mux is on (8).
- Xray includes pinned DNS host mappings and sends its `1.1.1.1` UDP resolver through the proxy. The tunnel uses IPv4 DNS answers because the current TUN bridge is IPv4-focused.
- The latest Xray requires flat VLESS/VMess/Trojan outbound settings. Older configs using `settings.vnext` or `settings.servers` fail to start.
- Routine engine output is suppressed from the app log after the connection is healthy; warnings, errors, and tunnel health failures are still retained.
- Exported `.akvpn` files are encrypted with AES-256-GCM and PBKDF2-HMAC-SHA256. Locking is enabled by default: the recipient enters the file password once, then sees a locked profile without editable configuration fields. You can optionally set an expiry date; expired profiles cannot connect, and an active locked-profile tunnel disconnects when it expires. Locked profile data is encrypted at rest with an Android Keystore key. This protects the normal app UI and stored data, but cannot prevent a determined user with a rooted or compromised device from extracting runtime secrets. The export dialog also allows unlocked exports. Use a unique password with at least 8 characters and share it separately. The import picker can open phone files and cloud-storage providers, and HTTPS config URLs are supported. Existing encrypted exports and plain account JSON remain importable.
- The launcher uses a custom DNS-shield icon.

## Build it without a computer (GitHub Actions)
1. Create a GitHub repository and upload everything in this folder (keep the .github folder).
2. Open the Actions tab -> "Build APK" -> Run workflow.
3. When it finishes, download the artifact AkimidyDnsVpn-debug-apk and install the .apk.
The workflow builds dnstt-client and Xray-core from source for Android arm64, builds the tun2socks library,
generates the JNI binding from the library it just built, then builds the APK.
If a step fails, open it, copy the error, and send it to me or to the assistant you are using.

## Build locally
Put libdnstt.so, libxray.so and libhev-socks5-tunnel.so (all arm64-v8a) into app/src/main/jniLibs/arm64-v8a/, run tools/gen_tproxy_binding.py against the library source, then build with Android Studio.

## Account format (paste it with the "Paste account JSON" button)
{"name":"My account","domain":"ns1.example.com","pubkey":"HEX FROM /etc/dnstt/server.pub","serverAddress":"127.0.0.1","serverPort":80,"resolvers":["8.8.8.8:53","1.1.1.1:53"],
 "protocol":"vless","id":"UUID","path":"/vless","host":""}

## Test plan (on a phone)
1. Connect, then on your server: journalctl -u akimidy-mux --since "2 minutes ago" --no-pager | grep xray   (expect /vless->xray)
2. Settings -> Show log: you should see "Starting tunnel via <resolver>" and then "Connected" in the status.
3. Put a wrong resolver FIRST in the list: within about a minute the app should switch to the next one.
4. Turn Wi-Fi off and on: the log should say "Network changed, restarting the tunnel".
5. Run a speed test through the tunnel and compare resolvers.

## Known limits / not done yet
- Not yet verified end-to-end on a phone. The three native pieces (dnstt-client, Xray, tun2socks) are built by CI from upstream sources; a version change can break a build.
- arm64 only (almost all modern phones). 32-bit phones need extra builds.
- DoH/DoT work only with endpoints written as IP addresses or if the Android build resolves hostnames; the plain UDP resolver list is the tested path in design.
- One account at a time, no QR import, no per-app routing list (only the app itself is excluded).
- IPv4-focused: IPv6 is dropped inside the tunnel on purpose.
- Licences: Xray-core is MPL-2.0, hev-socks5-tunnel is MIT, dnstt is public domain as far as I know. Check each before you distribute the app.
