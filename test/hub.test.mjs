// Runs the built Mac app on a private pasteboard and connects simulated phones to it.
// Usage: mac/build.sh --no-install && node --test test/hub.test.mjs
import { after, before, test } from "node:test";
import assert from "node:assert/strict";
import { execFileSync, spawn } from "node:child_process";
import { mkdtempSync, readFileSync, rmSync, statSync, writeFileSync } from "node:fs";
import { createServer } from "node:net";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { setTimeout as sleep } from "node:timers/promises";

const root = join(import.meta.dirname, "..");
const home = mkdtempSync(join(tmpdir(), "myclip-"));
const port = 3999;
const board = `myclip-test-${process.pid}`;
const tool = join(home, "pasteboard");
let app;

const mac = (...args) => execFileSync(tool, [board, ...args], { encoding: "utf8" });
const wait = async (check, ms = 5000) => {
  for (const end = Date.now() + ms; Date.now() < end; await sleep(40)) {
    const value = await check();
    if (value) return value;
  }
  assert.fail("Timed out");
};

function launch() {
  app = spawn(join(root, "mac/dist/MyClip.app/Contents/MacOS/MyClip"), {
    env: { ...process.env, MYCLIP_HOST: "127.0.0.1", MYCLIP_PORT: port, MYCLIP_HOME: home, MYCLIP_PASTEBOARD: board, MYCLIP_CODE: "code", MYCLIP_PHONE: port + 1 },
    stdio: "ignore",
  });
}

class Phone {
  constructor(id) { Object.assign(this, { id, clips: [], messages: [], receipts: [] }); }
  async connect(extra = {}) {
    this.ws = await wait(() => new Promise((done) => {
      const ws = new WebSocket(`ws://127.0.0.1:${port}`);
      ws.onopen = () => done(ws);
      ws.onerror = () => done(null);
    }));
    this.ws.binaryType = "arraybuffer";
    this.closed = false;
    this.ws.onclose = () => (this.closed = true);
    this.ws.onmessage = ({ data }) => {
      if (typeof data === "string") {
        const m = JSON.parse(data);
        this.messages.push(m);
        if (m.token) this.token = m.token;
        if (m.type === "devices") this.devices = m.devices;
        if (m.type === "receipt") this.receipts.push(m.clip);
      } else {
        const bytes = Buffer.from(data), n = bytes.readUInt32BE();
        this.clips.push({ ...JSON.parse(bytes.subarray(4, 4 + n)), data: bytes.subarray(4 + n) });
      }
    };
    this.json({ type: "hello", id: this.id, name: this.id, ...(this.token ? { token: this.token } : { code: "code" }), ...extra });
    return this;
  }
  json(m) { this.ws.send(JSON.stringify(m)); }
  async copy(data, { mime = "text/plain", age = 0, clip = crypto.randomUUID(), code } = {}) {
    const header = Buffer.from(JSON.stringify({ clip, mime, age, code })), size = Buffer.alloc(4);
    size.writeUInt32BE(header.length);
    this.ws.send(Buffer.concat([size, header, Buffer.from(data)]));
    await wait(() => this.receipts.includes(clip));
  }
  has(text) { return this.clips.some((c) => c.data.toString() === text); }
  device(kind) { return this.devices?.find((d) => (kind === "mac" ? d.kind === "mac" : d.id === kind)); }
  async close() { this.ws.close(); await wait(() => this.closed); }
}

const a = new Phone("phone-a"), b = new Phone("phone-b");
const png = Buffer.from("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==", "base64");

before(async () => {
  execFileSync("swiftc", [join(root, "test/pasteboard.swift"), "-o", tool]);
  launch();
  await a.connect();
  await b.connect();
  await wait(() => a.devices?.length === 3);
});
after(() => {
  app.kill();
  rmSync(home, { recursive: true, force: true });
  execFileSync("defaults", ["delete", "com.kalenwallin.myclip.test"]);
});

test("rejects unknown phones and wrong tokens", async () => {
  for (const hello of [{ token: "nope" }, { code: "wrong" }]) {
    const stranger = new Phone("stranger");
    await stranger.connect({ code: undefined, ...hello });
    await wait(() => stranger.closed);
    assert.deepEqual(stranger.messages, [{ type: "denied" }]);
  }
  const imposter = new Phone("phone-a");
  await imposter.connect({ code: undefined, token: "guess" });
  await wait(() => imposter.closed);
  assert.equal(a.closed, false);
});

test("offers to pair with a phone that is waiting", async () => {
  const lines = [];
  const phone = createServer((link) => {
    let line = "";
    link.on("data", (data) => (line += data)).on("end", () => lines.push(line)).on("error", () => {});
  }).listen(port + 1, "127.0.0.1");
  await wait(() => lines.length > 1, 8000);
  phone.close();
  const { type, code, number, port: to, name } = JSON.parse(lines[0]);
  assert.deepEqual([type, code, to], ["offer", "code", port]);
  assert.match(number, /^\d{4}$/);
  assert.ok(name);
  assert.equal(lines[0], lines[1]);
});

test("stores hashed tokens in a private file", () => {
  const file = join(home, "devices.json");
  assert.equal(statSync(file).mode & 0o777, 0o600);
  assert.ok(!readFileSync(file, "utf8").includes(a.token));
});

test("text goes from phone to Mac and the other phone, without an echo", async () => {
  await a.copy("hello 👋");
  await wait(() => mac("get") === "hello 👋");
  await wait(() => b.has("hello 👋"));
  await sleep(700);
  assert.equal(a.clips.length, 0);
  assert.equal(b.clips.length, 1);
});

test("a one-time code stays marked, so other phones don't save it", async () => {
  await a.copy("482913", { code: true });
  await wait(() => mac("get") === "482913" && b.has("482913"));
  assert.equal(b.clips.at(-1).code, true);
  await a.copy("just text");
  await wait(() => b.has("just text"));
  assert.equal(b.clips.at(-1).code, undefined);
});

test("text goes from Mac to phones", async () => {
  mac("set", "from the mac");
  await wait(() => a.has("from the mac") && b.has("from the mac"));
});

test("images go both ways unchanged", async () => {
  await a.copy(png, { mime: "image/png" });
  await wait(() => mac("type").includes("public.png"));
  assert.ok(Number(mac("tiff")) > 0);
  await wait(() => b.clips.at(-1).data.equals(png));
  writeFileSync(join(home, "x.png"), Buffer.concat([png, Buffer.from("x")]));
  mac("png", join(home, "x.png"));
  await wait(() => a.clips.at(-1)?.mime === "image/png" && a.clips.at(-1).data.length === png.length + 1);
});

test("an image that Clop compresses is not sent back as a new copy", async () => {
  await a.copy(png, { mime: "image/png" });
  await wait(() => b.clips.at(-1).data.equals(png));
  const seen = [a.clips.length, b.clips.length];
  writeFileSync(join(home, "small.png"), png.subarray(0, -1));
  mac("clop", join(home, "small.png"));
  await sleep(900);
  assert.deepEqual([a.clips.length, b.clips.length], seen);
  // The next clip still arrives, even right after Clop.
  mac("clop", join(home, "small.png"));
  await a.copy("after clop");
  await wait(() => mac("get") === "after clop");
  // An image copied on the Mac still syncs.
  mac("clop", join(home, "small.png"));
  mac("png", join(home, "small.png"));
  await wait(() => a.clips.at(-1)?.data.length === png.length - 1);
});

test("a large image arrives whole", async () => {
  const big = Buffer.concat([png, Buffer.alloc(14 * 1024 * 1024, 7)]);
  await a.copy(big, { mime: "image/png" });
  await wait(() => b.clips.at(-1).data.length === big.length);
  assert.ok(b.clips.at(-1).data.equals(big));
});

test("an old phone clip never replaces a newer Mac copy", async () => {
  mac("set", "newer");
  await wait(() => a.has("newer"));
  await b.copy("stale", { age: 60_000 });
  await sleep(300);
  assert.equal(mac("get"), "newer");
  assert.ok(!a.has("stale"));
});

test("passwords stay on the Mac and still count as the newest copy", async () => {
  mac("secret", "hunter2");
  await sleep(900);
  await b.copy("older than the password", { age: 5000 });
  await sleep(200);
  assert.equal(mac("get"), "hunter2");
  assert.ok(!a.has("hunter2") && !b.has("hunter2"));
});

test("a phone can switch another phone off and on", async () => {
  a.json({ type: "toggle", id: "phone-b", enabled: false });
  await wait(() => b.device("phone-b")?.enabled === false);
  await a.copy("not for b");
  await b.copy("ignored from b");
  await wait(() => mac("get") === "not for b");
  assert.ok(!b.has("not for b") && !a.has("ignored from b"));
  a.json({ type: "toggle", id: "phone-b", enabled: true });
  await wait(() => b.device("phone-b")?.enabled === true);
  await sleep(200);
  assert.ok(!b.has("not for b"));
  await a.copy("for b again");
  await wait(() => b.has("for b again"));
});

test("a phone can switch the Mac off while phones keep syncing", async () => {
  a.json({ type: "toggle", id: a.device("mac").id, enabled: false });
  await wait(() => b.device("mac").enabled === false);
  await a.copy("phones only");
  await wait(() => b.has("phones only"));
  assert.equal(mac("get"), "for b again");
  mac("set", "mac is off");
  await sleep(800);
  assert.ok(!a.has("mac is off"));
  a.json({ type: "toggle", id: a.device("mac").id, enabled: true });
  await wait(() => b.device("mac").enabled === true);
});

test("a reconnecting phone gets the latest clip once", async () => {
  await b.close();
  await wait(() => a.device("phone-b").online === false);
  mac("set", "while away");
  await wait(() => a.has("while away"));
  await b.connect();
  const id = (await wait(() => b.clips.find((c) => c.data.toString() === "while away"))).clip;
  const count = b.clips.length;
  await b.close();
  await b.connect({ clip: id });
  await sleep(300);
  assert.equal(b.clips.length, count);
  await b.close();
  // It copied something of its own after that clip.
  await b.connect({ age: 0 });
  await sleep(300);
  assert.equal(b.clips.length, count);
});

test("a switch flipped offline applies on reconnect", async () => {
  await b.close();
  await b.connect({ enabled: false });
  await wait(() => a.device("phone-b").enabled === false);
  await b.close();
  await b.connect({ enabled: true });
  await wait(() => a.device("phone-b").enabled === true);
});

test("ignores malformed messages", async () => {
  a.ws.send("not json");
  a.ws.send(Buffer.from([255, 255, 255, 255, 1]));
  a.ws.send(Buffer.alloc(3));
  await a.copy("still works");
  await wait(() => mac("get") === "still works");
});

test("pairings and switches survive a restart, and an old clip can't replace a newer one", async () => {
  a.json({ type: "toggle", id: "phone-b", enabled: false });
  await wait(() => b.device("phone-b").enabled === false);
  mac("set", "before restart");
  await wait(() => a.has("before restart"));
  app.kill();
  await wait(() => a.closed && b.closed);
  launch();
  await a.connect({ code: undefined });
  await wait(() => a.device("phone-b")?.enabled === false);
  await a.copy("stale after restart", { age: 60_000 });
  await sleep(300);
  assert.equal(mac("get"), "before restart");
});
