# Public demo

The demo runs on one small server, from the same `compose.yaml` as development with [`compose.prod.yaml`](../../compose.prod.yaml)
on top. Cloudflare holds the domain, ends HTTPS and brings the requests to the server through a tunnel, so the server
opens no port to the Internet except SSH. A release tag deploys itself: [`deploy.yml`](../../.github/workflows/deploy.yml)
builds the image, pushes it to the GitHub container registry, and starts it on the server over SSH.

```
visitor ── HTTPS ──▶ Cloudflare ◀── tunnel (outbound) ── cloudflared ─▶ nginx ─▶ api ×2 ─▶ PostgreSQL
                                                                                  worker ─▶ Kafka
```

The money is not real and the data starts over every night. nginx limits each visitor to 10 requests a second (bursts
of 30) and to 10 sign-ups or logins a minute, takes bodies up to 16 KB, and serves no actuator endpoint except
`/actuator/health`. There is no built-in account: every visitor signs up. Nobody can become an operator from outside
the server, so the review step of a payment over the plan limit can only be shown with `scripts/demo.sh`, on the server.

## What it needs

| | |
|---|---|
| Server | 2 vCPU, 4 GB RAM, Ubuntu 24.04 or similar. The memory limits add up to about 2.9 GB. |
| Domain | Its DNS on Cloudflare (a free plan is enough). |
| GitHub | This repository, with an environment named `demo` holding the secrets below. |

## Setting up, once

### 1. The server

As root, install Docker Engine with the Compose plugin ([docs.docker.com/engine/install](https://docs.docker.com/engine/install/)),
then make a user that does nothing but run the demo:

```bash
adduser --disabled-password --gecos "" deploy
usermod -aG docker deploy      # membership of docker is as good as root: keep this user's key for deploys only
apt-get install -y jq          # for scripts/demo.sh
ufw allow OpenSSH && ufw enable
```

Turn off password logins (`PasswordAuthentication no` in `/etc/ssh/sshd_config`). On your own machine make a key pair
for the deploys, with no passphrase, and put the public half in `/home/deploy/.ssh/authorized_keys`:

```bash
ssh-keygen -t ed25519 -N "" -C ledgerly-deploy -f ledgerly-deploy
```

As `deploy`, create the deploy directory and its `.env` from [`env.example`](env.example), with the secrets filled in:

```bash
mkdir -p ~/ledgerly && cd ~/ledgerly
nano .env                      # paste env.example, then fill in POSTGRES_PASSWORD, LEDGERLY_SECURITY_JWT_SECRET, TUNNEL_TOKEN
chmod 600 .env
```

### 2. Cloudflare

1. Add the domain to Cloudflare and point its name servers there.
2. In Zero Trust, under Networks, Tunnels, create a tunnel of type Cloudflared. Choose Docker as the environment and
   copy the token from the command shown (the long value after `--token`) into `TUNNEL_TOKEN` in `.env`.
3. Give the tunnel a public hostname, such as `ledgerly.example.com`, with service type HTTP and URL `nginx:8080`.
4. Leave Bot Fight Mode off for this hostname: it answers API clients such as curl with a challenge page, and so it
   would fail the deploy's health check.

### 3. GitHub

In the repository's settings, under Environments, create `demo` and add:

| Name | Kind | Value |
|---|---|---|
| `DEPLOY_HOST` | secret | The server's address |
| `DEPLOY_USER` | secret | `deploy` |
| `DEPLOY_SSH_KEY` | secret | The private key, the whole of the file `ledgerly-deploy` |
| `DEPLOY_KNOWN_HOSTS` | secret | The output of `ssh-keyscan -t ed25519 <server>`, run where you trust the network |
| `DEMO_URL` | variable | `https://ledgerly.example.com` |

The first deploy creates the image's package, private. Under the package's settings make it public, then run the
failed job again. Otherwise the server cannot pull it.

### 4. The nightly job

As `deploy`, with `crontab -e`:

```
30 3 * * * $HOME/ledgerly/infra/deploy/nightly.sh >> $HOME/ledgerly/nightly.log 2>&1
```

[`nightly.sh`](nightly.sh) dumps the database to `~/ledgerly/backups` (the newest seven are kept), then removes the
containers and the database volume and starts everything again.

## Releasing

Tag a commit of `main` that CI has passed, and push the tag:

```bash
git tag v2.0.0 && git push origin v2.0.0
```

The workflow copies the Compose files to `~/ledgerly`, runs [`release.sh`](release.sh) with the new image, which waits
until every container is healthy, and finally asks for `/actuator/health` through the public URL. The job fails if any
step does.

## Running it

On the server, in `~/ledgerly` (`.env` there names the Compose files and the profile, so plain `docker compose` works):

| | |
|---|---|
| State and logs | `docker compose ps`, `docker compose logs -f api worker` |
| The tour, through the public URL | `LEDGERLY_URL=https://ledgerly.example.com scripts/demo.sh` |
| Go back to an earlier release | `infra/deploy/release.sh ghcr.io/<owner>/ledgerly:<earlier tag>` |
| Restore a dump | `docker compose exec -T postgres pg_restore -U ledgerly -d ledger --clean < backups/<file>.dump` |
| Check the ledger (no rows means sound) | `docker compose exec -T postgres psql -U ledgerly -d ledger -tA < scripts/invariants.sql` |

Going back is only safe over a database that the newer release has not migrated: Flyway ignores the migrations it
does not know, but the older code may not fit the newer schema. After the nightly reset any release can run.
