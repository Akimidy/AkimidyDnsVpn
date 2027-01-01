from pathlib import Path
import re
import shutil
import sys

root = Path("app/src/main/java/com/akimidy/dnsvpn")
account_file = root / "account/VpnAccount.kt"
activity_file = root / "MainActivity.kt"
xray_file = root / "xray/XrayConfigBuilder.kt"

for f in (account_file, activity_file, xray_file):
    if not f.exists():
        sys.exit(f"STOP: File not found: {f}")

account = account_file.read_text()
activity = activity_file.read_text()
xray = xray_file.read_text()

# Back up files before editing.
for f in (account_file, activity_file, xray_file):
    shutil.copy2(f, f.with_suffix(f.suffix + ".bak"))

# Add persistent account properties.
if "val serverAddress:" not in account:
    account, count = re.subn(
        r"(data class VpnAccount\(\s*)",
        r'\1    val serverAddress: String = "127.0.0.1",\n'
        r'    val serverPort: Int = 80,\n',
        account, count=1
    )
    if count != 1:
        sys.exit("STOP: Could not safely update VpnAccount constructor.")

# Include fields in JSON serialization.
if 'put("serverAddress"' not in account:
    account, count = re.subn(
        r'JSONObject\(\)\s*(?=\s*\.put\("name",\s*name\))',
        'JSONObject()\n            .put("serverAddress", serverAddress)\n'
        '            .put("serverPort", serverPort)',
        account, count=1
    )
    if count != 1:
        sys.exit("STOP: Could not find the expected toJson structure. Backups were created.")

# Include fields when restoring saved accounts.
if "serverAddress = " not in account:
    account, count = re.subn(
        r'(fromJson.*?VpnAccount\(\s*)',
        r'\1            serverAddress = json.optString("serverAddress", "127.0.0.1"),\n'
        r'            serverPort = json.optInt("serverPort", 80),\n',
        account, count=1, flags=re.S
    )
    if count != 1:
        sys.exit("STOP: Could not safely update fromJson. Backups were created.")

# Add UI variables and fields if the expected structure is present.
if "serverAddressField" not in activity:
    if "private lateinit var domainField: EditText" not in activity:
        sys.exit("STOP: MainActivity layout differs from the expected version. Backups were created.")
    activity = activity.replace(
        "private lateinit var domainField: EditText",
        "private lateinit var domainField: EditText\n"
        "    private lateinit var serverAddressField: EditText\n"
        "    private lateinit var serverPortField: EditText",
        1
    )
    # Place the controls immediately after the existing DNSTT domain control.
    if 'domainField = edit(' not in activity:
        sys.exit("STOP: Could not find domainField initialization. Backups were created.")
    activity = re.sub(
        r'(domainField\s*=\s*edit\([^\n]*\)\s*)',
        r'\1\n        serverAddressField = edit(root, "Server Address", "127.0.0.1", "127.0.0.1")\n'
        r'        serverPortField = edit(root, "Server Port", "80", "80")',
        activity, count=1
    )
    if "serverAddressField = edit(" not in activity:
        sys.exit("STOP: Could not insert UI fields. Backups were created.")

# Save values into each account.
if "serverAddress = serverAddressField" not in activity:
    activity, count = re.subn(
        r'(name\s*=\s*nameField\.text\.toString\(\).*?,\s*)',
        r'\1        serverAddress = serverAddressField.text.toString().trim().ifBlank { "127.0.0.1" },\n'
        r'        serverPort = serverPortField.text.toString().trim().toIntOrNull() ?: 80,\n',
        activity, count=1, flags=re.S
    )
    if count != 1:
        sys.exit("STOP: Could not safely connect UI fields to readAccount. Backups were created.")

# Make Xray diagnostics more informative without bypassing DNSTT.
xray = xray.replace(
    '.put("loglevel", "warning")',
    '.put("loglevel", "debug")'
)

account_file.write_text(account)
activity_file.write_text(activity)
xray_file.write_text(xray)

print("Updated account model, UI fields, and Xray log level.")
print("Backups saved as .bak files beside the original Kotlin files.")
print("IMPORTANT: address/port fields are stored, but are not yet wired into remote routing.")
print("127.0.0.1:80 refers to the phone itself, not your VPS.")
