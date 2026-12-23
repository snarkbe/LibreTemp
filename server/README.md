# LibreTemp server: install guides

What the server does, its accounts and its settings: [main README](../README.md#libretemp-server-optional).

## 1. Run it on Unraid

The image is on Docker Hub: `snarkbe/libretemp-server` (tags `latest` and `<version>`,
e.g. `1.2.0`). Create the data folder
(Unraid terminal):

```sh
mkdir -p /mnt/user/appdata/libretemp && chown 99:100 /mnt/user/appdata/libretemp
```

Then either:

* **Unraid template**: copy `server/unraid/libretemp-server.xml` to
  `/boot/config/plugins/dockerMan/templates-user/my-libretemp-server.xml`, then
  *Docker → Add Container → Template: libretemp-server* → Apply; or
* **docker compose**: `docker compose up -d` in `server/` (data in `server/data`,
  which must be writable by `99:100`).

Settings are environment variables: [list](../README.md#settings). Once your account exists, set
`LIBRETEMP_ALLOW_REGISTRATION=false`.

## 2. Publish it with Nginx Proxy Manager

1. DNS: an `A`/`CNAME` record, e.g. `temp.example.com`, to your public IP (443 forwarded to NPM).
2. NPM → *Hosts → Proxy Hosts → Add*: domain `temp.example.com`, scheme `http`, forward host =
   Unraid IP and host port `8780` (or the container name and port `8080` on a shared Docker network),
   *Block common exploits*.
3. *SSL* tab: Let's Encrypt certificate, *Force SSL*, *HTTP/2*.
4. Open `https://temp.example.com/` → web UI; `https://temp.example.com/health` → `{"status": "ok"}`.

Private only? Skip the port forward and use the LAN address or a VPN (WireGuard/Tailscale).
Plain `http://` works but sends passwords in clear text.

## 3. Build and publish the image

On a PC with Docker, logged in to Docker Hub as `snarkbe` (replace `<version>`, e.g. `1.2.0`):

```sh
cd server
docker build --platform linux/amd64 -t snarkbe/libretemp-server:<version> -t snarkbe/libretemp-server:latest .
docker push snarkbe/libretemp-server:<version> && docker push snarkbe/libretemp-server:latest
```

Unraid then offers the update (*Docker → Check for updates*). Without Docker Hub, build on Unraid
itself: `docker build -t snarkbe/libretemp-server:latest .` in a copy of `server/`.
