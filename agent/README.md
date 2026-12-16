# HODS Agent — Astra Linux SE 1.8.6

This is the external execution service controlled by the Android H-Orchestra HODS application layer. It does not create a second orchestrator. Android remains the authority for project policy, user approval, operation correlation and Room audit records.

## Security model

- HTTPS is mandatory. Install a certificate whose chain is trusted by Android and configure its OkHttp SPKI SHA-256 pin in `HODS_TLS_FINGERPRINT`.
- Pairing is single-use. The pairing code expires after ten minutes and is read from `/var/lib/hods-agent/pairing.code`; after successful pairing it is deleted. The returned bearer credential is stored by Android in Android Keystore and expires after one year.
- The service runs as the unprivileged `hods-agent` account. It never accepts a shell command from a client.
- BUILD and TEST use fixed Gradle profiles only and run inside `bubblewrap` with isolated namespaces and no network. If `bwrap` is missing, execution fails closed.
- CODE_CHANGE accepts explicit relative-path file contents only, requires a policy approval ID, rejects path traversal and symlink escape, and returns bounded unified diffs.
- Audit data is stored in `/var/lib/hods-agent/audit.jsonl`; execution state is stored in SQLite. Credentials and source text are excluded from the audit journal.
- Gradle must already be provisioned in the workspace cache at `.gradle-home` because build profiles run with `--offline` and `GRADLE_USER_HOME` is isolated inside that workspace. No package download is performed by the executor.

## Installation outline

1. On Astra Linux SE 1.8.6 install Python 3, `python3-venv`, `bubblewrap`, Java 17 and the required project build toolchain from approved repositories.
2. Create the dedicated account and directories:

   ```sh
   useradd --system --home /var/lib/hods-agent --shell /usr/sbin/nologin hods-agent
   install -d -o hods-agent -g hods-agent -m 0700 /var/lib/hods-agent/workspaces
   install -d -o root -g hods-agent -m 0750 /etc/hods-agent
   ```

3. Install this package tree under `/opt/hods-agent`, create a virtual environment and install `agent/requirements.txt` from an approved local wheelhouse.
4. Provision a TLS certificate and private key readable by the service account. Set `HODS_TLS_FINGERPRINT` to the base64 SHA-256 SubjectPublicKeyInfo pin (without the `sha256/` prefix).
5. Create a one-time pairing code:

   ```sh
   umask 077
   openssl rand -hex 24 > /var/lib/hods-agent/pairing.code
   chown root:hods-agent /var/lib/hods-agent/pairing.code
   chown hods-agent:hods-agent /var/lib/hods-agent/pairing.code
   chmod 0600 /var/lib/hods-agent/pairing.code
   ```

6. Copy `systemd/hods-agent.service` to `/etc/systemd/system/`, create `/etc/hods-agent/agent.env` from `agent.env.example`, then enable and start the service.
7. In H-Orchestra, pair using the HTTPS URL, one-time code and matching SPKI pin. Confirm that the returned identity reports Astra Linux SE 1.8.6.
8. Provision each project workspace under `/var/lib/hods-agent/workspaces/<project-uuid>`. The Android project ID is the workspace reference; clients cannot submit arbitrary filesystem paths.

## Configuration

See `agent.env.example`. Do not commit the real certificate, private key, pairing code, or bearer credential.

## Current limitations

The first runtime provides REST execution and status polling. WebSocket event streaming, credential rotation/revocation UI, Debian package generation, artifact download endpoints, automatic workspace provisioning and target-machine acceptance tests remain separate delivery items. The systemd sandbox and bubblewrap behavior must be validated on the actual Astra Linux SE 1.8.6 host before production use.
