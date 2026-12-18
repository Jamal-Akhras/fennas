# Deploying Fennas

The quickstart in the [README](../README.md#quickstart) runs the server jar. This page covers the image and a systemd service.

## With Docker

Each version is published as `ghcr.io/jamal-akhras/fennas:<version>` for
amd64 and arm64. Create the config and its secrets with the image itself,
writing them to the current folder as your own user:

```bash
docker run --rm --user "$(id -u):$(id -g)" -v "$PWD:/work" -w /work \
  ghcr.io/jamal-akhras/fennas:0.1.0 init
```

On Windows, Docker Desktop writes the files as you, so leave out `--user`. In
PowerShell:

```powershell
docker run --rm -v "${PWD}:/work" -w /work ghcr.io/jamal-akhras/fennas:0.1.0 init
```

The other commands here are for bash; in PowerShell, end each continued line
with a backtick instead of `\`, and write `${PWD}` for `$PWD`.

In `fennas.yaml`, point the provider at `host.docker.internal` instead of
`localhost`. Then start it in the same folder, as you, so the audit trail
lands in `./audit`:

```bash
docker run -d --name fennas --user "$(id -u):$(id -g)" \
  -v "$PWD:/work" -w /work -e FENNAS_CONFIG=/work/fennas.yaml \
  --env-file fennas.env \
  --add-host=host.docker.internal:host-gateway \
  -p 127.0.0.1:8080:8080 -p 127.0.0.1:8081:8081 -p 127.0.0.1:9090:9090 \
  ghcr.io/jamal-akhras/fennas:0.1.0
```

On Windows, leave out `--user`, as for `init`. The folder is mounted, not the
file, because the console replaces `fennas.yaml` and keeps earlier versions
in `config-history/`. The console is at `http://127.0.0.1:8081/console/`, and
edits are on. For a config the console must not change, remove
`FENNAS_ADMIN_EDITS` from `fennas.env` and add `:ro` to the mount of a
folder that holds only the config. Point `audit.directory` at a folder
Fennas can still write.

The `--add-host` line makes `host.docker.internal` work on Linux too; Docker
Desktop provides it already. On Linux, Ollama itself listens only on
`127.0.0.1`, which the container cannot reach. Start Ollama with
`OLLAMA_HOST=0.0.0.0`; it then listens on every interface, so keep its port
off the public network.

Each image comes with a signed record of how it was built. Check it before you
run it:

```bash
gh attestation verify oci://ghcr.io/jamal-akhras/fennas:<version> --owner Jamal-Akhras
```

## Experimental image OCR beta

In the 0.2.0 candidate, the bundled native reader is off by default. To try
it, set the Spring startup property `fennas.attachments.enabled=true`, or set
`FENNAS_ATTACHMENTS_ENABLED=true` in the server environment (for example,
in the Docker or systemd environment file) and restart.
Embedded gateways also need `fennas-attachments` on the classpath to use the
bundled reader. This is an instance-wide opt-in, not a setting in
`fennas.yaml` or a tenant trust selector.

Enable it only on a gateway restricted to trusted image sources. The reader
runs in the gateway process and untrusted-image OCR is unsupported while
the [native crash advisory](releases/0.2.0.md#gates-before-tagging) remains
open. A request timeout does not contain a native crash. With the bundled
reader off, attachments that require inspection are refused. An explicit
`unread-attachments` allowance still sends files unread, and a policy with no
active detectors also leaves attachments unread. Covering detected values
requires a separate `cover-images` policy allowance for the effective data
class; disabling covering does not disable OCR.

## As a systemd service

The unit below expects:

- a `fennas` user, for example from
  `useradd --system --no-create-home fennas`
- the server jar at `/opt/fennas/fennas.jar`, and Java 25 at
  `/usr/bin/java`
- `fennas.yaml` and `fennas.env` in `/etc/fennas`, with `fennas.yaml`
  readable by the `fennas` user

Save it as `/etc/systemd/system/fennas.service`:

```ini
[Unit]
Description=Fennas, a policy and audit gateway for LLM traffic
Wants=network-online.target
After=network-online.target

[Service]
User=fennas
StateDirectory=fennas
EnvironmentFile=/etc/fennas/fennas.env
Environment=FENNAS_CONFIG=/etc/fennas/fennas.yaml
Environment=FENNAS_ADDRESS=0.0.0.0
ExecStart=/usr/bin/java -XX:+ExitOnOutOfMemoryError -jar /opt/fennas/fennas.jar
Restart=on-failure

[Install]
WantedBy=multi-user.target
```

- **`FENNAS_ADDRESS`** is only needed when clients run on other machines or
  in containers. Without it, they get a connection error.
- **`FENNAS_METRICS_ADDRESS`** works the same way for port 9090. Add
  `Environment=FENNAS_METRICS_ADDRESS=0.0.0.0` only if a Prometheus server on
  another machine scrapes this one, and let only that server reach the port.
  The metrics carry tenant names and spend with no authentication.
- **`fennas.env`** holds the audit secrets and the admin token as
  `NAME=value` lines. Make it readable by root only.
- **Set `audit.directory` to `/var/lib/fennas/audit`.** A relative directory
  is resolved next to the config file, and `/etc/fennas` is not writable.
- **`/etc/fennas` is not writable**, so remove `FENNAS_ADMIN_EDITS=file`
  from `fennas.env`, or Fennas stops at startup and says so. To use the
  console's edits, keep `fennas.yaml` in `/var/lib/fennas` and point
  `FENNAS_CONFIG` there.
- **Start it** with `systemctl enable --now fennas`. `journalctl -u fennas`
  shows the addresses the gateway, the admin API and the metrics port listen on.
- **Memory:** each call in flight holds its request and answer, up to
  `fennas.max-request-size` (16 MB) and `fennas.max-response-size`
  (32 MB). A slow model lets calls pile up, so give its provider a
  `concurrent` limit, and set `-Xmx` to about half the machine's or
  container's memory. `-XX:+ExitOnOutOfMemoryError` with `Restart=on-failure`
  turns running out into a clean restart.
  When scanning attachments, allow room outside the heap for decoded images
  and the native OCR engines. Four simultaneous large-image covers reached
  about 957 MiB of process RSS in one Linux x86-64 measurement with
  `-Xmx1200m`. This is a sizing example, not a maximum. Measure process RSS
  with your image sizes and reader count before setting a container limit.
