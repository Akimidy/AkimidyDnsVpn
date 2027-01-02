# Akimidy tunnel (V2Ray over a DNSTT tunnel)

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
- Xray timeouts are set for a slow DNS tunnel (handshake 12 s, half-close 5/30 s, idle 600 s). Xray mux is optional and defaults off because XUDP can reject UDP/443 (QUIC) traffic.
- Xray includes pinned DNS host mappings and sends its `1.1.1.1` UDP resolver through the proxy. The tunnel uses IPv4 DNS answers because the current TUN bridge is IPv4-focused.
- The latest Xray requires flat VLESS/VMess/Trojan outbound settings. Older configs using `settings.vnext` or `settings.servers` fail to start.
- Routine engine output is suppressed from the app log after the connection is healthy; warnings, errors, and tunnel health failures are still retained.
- The app stores multiple named profiles and displays them in a selectable list. Locked `.akvpn` profiles hide settings and can have an expiry; expired profiles cannot connect and active locked-profile tunnels disconnect at expiry. Locked profile data is encrypted at rest with an Android Keystore key. The export dialog independently lets you lock the profile and require a file password (AES-256-GCM / PBKDF2-HMAC-SHA256); a password must be at least 8 characters. Unlocked and password-free exports are also supported. Cloud export creates an unlisted GitHub Gist using a token supplied for that upload; anyone with the link can fetch it, so protect sensitive configs with a password. Gist links and raw HTTPS links are supported by cloud import. `.akvpn` files can be opened or shared into Akimidy tunnel on Android. Existing encrypted exports and plain account JSON remain importable.
- The app status shows only the connection state; the non-live Connection history screen stores timestamped connect, health-check, reconnect, network-change, expiry and disconnect events (not routine engine logs).
- The launcher uses a custom DNS-shield icon.

## Build it without a computer (GitHub Actions)
1. Create a GitHub repository and upload everything in this folder (keep the .github folder).
2. Open the Actions tab -> "Build APK" -> Run workflow.
3. Download the artifact `AkimidyTunnel-debug-apk-arm` and extract the downloaded ZIP. Install the `app-debug.apk` inside it; do not try to install the ZIP itself.
The workflow builds dnstt-client and Xray-core from source for Android 64-bit ARM and 32-bit ARM, builds both tun2socks libraries,
generates the JNI binding from the library it just built, then builds the APK.
If a step fails, open it, copy the error, and send it to me or to the assistant you are using.

## Build locally
Put libdnstt.so, libxray.so and libhev-socks5-tunnel.so for each ABI into `app/src/main/jniLibs/arm64-v8a/` and `app/src/main/jniLibs/armeabi-v7a/`, run `tools/gen_tproxy_binding.py` against the library source, then build with Android Studio.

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
- Supports 64-bit ARM (`arm64-v8a`) and 32-bit ARM (`armeabi-v7a`). x86/x86_64 devices are not included. Installing a new CI debug APK over an existing app signed by a different key may require uninstalling the old app first; uninstalling removes local profiles. For consistent in-place updates, sign builds with the same private release keystore.
- DoH/DoT work only with endpoints written as IP addresses or if the Android build resolves hostnames; the plain UDP resolver list is the tested path in design.
- No QR import or per-app routing list (only the app itself is excluded).
- IPv4-focused: IPv6 is dropped inside the tunnel on purpose.
- Licences: Xray-core is MPL-2.0, hev-socks5-tunnel is MIT, dnstt is public domain as far as I know. Check each before you distribute the app.
