# hoellenwecker

Start and stop one Linux PC from an Android app or launcher widget. The server sends Wake-on-LAN, persists the run deadline, and tells the PC when to shut down. The phone displays the deadline and the last confirmed check-in. The app reminds you 10 minutes before expiry and lets you stop, add time, or pick a new end time.

See the [implementation plan](PLAN.md) and [MIT license](LICENSE).

## Deploy the server

Use a Linux host with Docker Compose on the same broadcast LAN as the target PC. Enable Wake-on-LAN in the target firmware and network driver. Give the server a stable LAN address and keep standby power available at the target.

1. Create the private environment file with `(umask 077; cp .env.example .env)`. Set `HW_IMAGE` to the release tag you want, `HW_LAN_BIND` to the server's LAN IPv4 address, `HW_LAN_NETWORK` to that subnet, and `HW_PC_MAC` to the target NIC's MAC. Generate the shared PC token with `openssl rand -hex 32` and set `HW_PC_TOKEN` to that value.
2. Place the certificates and keys in `certs/` as described below. Keep `.env` and the private keys private. The container runs as UID/GID 10001, which needs read access to the mounted files and write access to the `state` volume.
3. On a standard rootful Docker host, grant the container read access with `sudo chgrp 10001 certs certs/*.pem`, `sudo chmod 0750 certs`, and `sudo chmod 0640 certs/*.pem`. Run `docker compose up -d`. The named volume stores the database. Keep it when updating or restarting the service.
4. Forward TCP **16666** through both routers to the server. Keep TCP **16667** on the LAN and restrict it to the target PC in the host firewall. The LAN listener also checks the configured source subnet and PC token. WireGuard can remain available for troubleshooting. For LAN access over WireGuard, configure the route and firewall rules for the server address and ports you intend to use.

For a local container build, run `docker build -t hoellenwecker:local .`, set `HW_IMAGE=hoellenwecker:local` in `.env`, and start Compose.

### Certificates

| File or credential | Configuration |
| --- | --- |
| `certs/public-fullchain.pem` and `certs/public-key.pem` | Server certificate and key for the Android HTTPS origin. Use a certificate valid for the configured hostname and trusted by Android. |
| `certs/phone-ca.pem` | Dedicated CA certificate trusted by the server for phone client authentication. Only issue credentials for phones allowed to control this PC. |
| Phone PKCS#12 | Client certificate with `clientAuth`, its private key, and any issuing chain. Import this into Android as a user certificate and select it under **Connection**. |
| `certs/lan-cert.pem` and `certs/lan-key.pem` | LAN server certificate and key with a SAN matching the LAN host or IP used in `HW_CHECK_IN_URL`. |
| LAN CA certificate | Give the public CA certificate to the Linux installer. Keep CA private keys outside the service and target. |

For a single phone and a single LAN listener, you can create dedicated CAs and credentials with OpenSSL. Run this from the project directory after editing the LAN address in the first line. Supply the public HTTPS certificate separately.

```sh
LAN_IP=192.168.1.20
mkdir -p certs
umask 077
PKI_DIR=$(mktemp -d)

openssl req -x509 -newkey rsa:3072 -nodes -days 3650 -sha256 \
  -keyout "$PKI_DIR/phone-ca.key" -out certs/phone-ca.pem \
  -subj '/CN=hoellenwecker phone CA' \
  -addext 'basicConstraints=critical,CA:TRUE' -addext 'keyUsage=critical,keyCertSign,cRLSign'
openssl req -new -newkey rsa:2048 -nodes \
  -keyout "$PKI_DIR/phone.key" -out "$PKI_DIR/phone.csr" -subj '/CN=hoellenwecker phone'
printf '%s\n' 'basicConstraints=critical,CA:FALSE' 'extendedKeyUsage=clientAuth' \
  'keyUsage=critical,digitalSignature' 'subjectKeyIdentifier=hash' \
  'authorityKeyIdentifier=keyid,issuer' > "$PKI_DIR/phone.ext"
openssl x509 -req -in "$PKI_DIR/phone.csr" -CA certs/phone-ca.pem \
  -CAkey "$PKI_DIR/phone-ca.key" -CAserial "$PKI_DIR/phone.srl" -CAcreateserial \
  -days 365 -sha256 -extfile "$PKI_DIR/phone.ext" -out "$PKI_DIR/phone.pem"
openssl pkcs12 -export -name hoellenwecker -inkey "$PKI_DIR/phone.key" \
  -in "$PKI_DIR/phone.pem" -certfile certs/phone-ca.pem -out "$PKI_DIR/phone.p12"

openssl req -x509 -newkey rsa:3072 -nodes -days 3650 -sha256 \
  -keyout "$PKI_DIR/lan-ca.key" -out "$PKI_DIR/lan-ca.pem" \
  -subj '/CN=hoellenwecker LAN CA' \
  -addext 'basicConstraints=critical,CA:TRUE' -addext 'keyUsage=critical,keyCertSign,cRLSign'
openssl req -new -newkey rsa:2048 -nodes \
  -keyout certs/lan-key.pem -out "$PKI_DIR/lan.csr" -subj '/CN=hoellenwecker LAN'
printf '%s\n' 'basicConstraints=critical,CA:FALSE' 'extendedKeyUsage=serverAuth' \
  'keyUsage=critical,digitalSignature,keyEncipherment' 'subjectKeyIdentifier=hash' \
  'authorityKeyIdentifier=keyid,issuer' "subjectAltName=IP:$LAN_IP" > "$PKI_DIR/lan.ext"
openssl x509 -req -in "$PKI_DIR/lan.csr" -CA "$PKI_DIR/lan-ca.pem" \
  -CAkey "$PKI_DIR/lan-ca.key" -CAserial "$PKI_DIR/lan.srl" -CAcreateserial \
  -days 365 -sha256 -extfile "$PKI_DIR/lan.ext" -out certs/lan-cert.pem
```

Transfer `phone.p12` to Android and `lan-ca.pem` to the target PC. Store any CA keys you need for rotation securely outside the project. Restart the server after changing the mounted certificates.

## Install on the target Linux PC

The target needs systemd and Python 3. Copy the `pc/` directory and the LAN CA certificate to it. Copy `pc/check-in.env.example` to a private file, then set the LAN HTTPS URL and the same token configured on the server. The URL must end in `/v1/check-in`. Leave `HW_LAN_CA_FILE` at its default when using the installer.

```sh
sudo ./pc/install.sh ./check-in.env ./lan-ca.pem
systemctl list-timers hoellenwecker-check-in.timer
sudo journalctl -u hoellenwecker-check-in.service -f
```

The installer enables the timer immediately. The first successful check-in of an independently booted PC starts its 15-minute window. The timer checks in about once a minute and invokes `shutdown -h now` when the server orders a shutdown for that boot. A transport, TLS, or response error leaves the PC running and the timer retries. Once the server knows the boot ID, expiry or a stop recorded during an outage takes effect on the next successful check-in for that boot.

## Connect Android

Install `hoellenwecker.apk`, open **Connection**, and enter the server's HTTPS origin. The app defaults an omitted port to **16666**. Select the imported client certificate. Enable reminder notifications and allow exact reminders for the 10-minute alert. To add Start and Stop to the launcher, open the launcher widget picker and add **hoellenwecker**.

**Monitor PC in the background** discovers manual boots and keeps the widget current while the app is closed. It uses an ongoing Android notification and checks roughly every minute when Android allows it to run. If Android delays background networking or the phone is offline, a newly discovered deadline inside the reminder window produces a reminder as soon as the app sees it. The server still enforces the deadline. The **Run until** time picker uses the next occurrence of the chosen local time.

## Build and release

- Android requires JDK 17, Gradle 8.11.1 and Android SDK 35. From `android/`, run `gradle --no-daemon assembleDebug lintDebug`.
- Run server and check-in tests with `python3 -m unittest discover -s server -p 'test_*.py'`.
- Push a tag such as `v0.1.0` to publish `hoellenwecker.apk` on GitHub Releases and `ghcr.io/loki-afro/hoellenwecker:v0.1.0` for AMD64, ARM64, and ARMv7. For unauthenticated pulls, set the GHCR package visibility to public after the initial publication.

For APKs that can update an existing installation, configure the same signing key before the first release. For example, generate a PKCS#12 signing keystore with `keytool -genkeypair -keystore hoellenwecker.p12 -storetype PKCS12 -alias hoellenwecker -keyalg RSA -keysize 3072 -validity 10000`. Store the base64-encoded keystore as the GitHub Actions secret `APK_KEYSTORE_BASE64` and its password as `APK_STORE_PASSWORD`. With both secrets absent, the workflow makes an installable debug APK with an ephemeral key. It requires a fresh installation when the signing key changes.

## Deployment checks

1. On Android over cellular with WireGuard off, refresh status and send **Start**. Verify that Wake sent appears first, the machine starts, and the next check-in confirms it.
2. Shorten the run with **Run until** and confirm the reminder arrives at the 10-minute mark. Test both a duration extension and a selected end time. Verify that the deadline moves and the reminder is rescheduled.
3. Test **Stop**, then start again and let the next deadline expire. Confirm the PC powers off after its next poll in both cases.
4. Boot the target manually. Confirm the first check-in grants 15 minutes, later check-ins preserve that deadline, and Android shows the reminder about five minutes into the run.
5. Interrupt check-ins or restart the server during an active run. Verify the PC keeps running while the server is unreachable and continues the same run when check-ins recover before expiry.
