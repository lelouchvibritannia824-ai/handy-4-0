"""Discord-Bot fuer das Taschenhandy. Einstellungen ueber Umgebungsvariablen, siehe LIESMICH.txt."""
import asyncio, hashlib, json, os, secrets, sqlite3, time

import discord
from aiohttp import web
from discord import app_commands

TOKEN = os.environ["DISCORD_TOKEN"]
GUILD_ID = int(os.environ["GUILD_ID"])
CHANNEL_ID = int(os.environ["HANDY_CHANNEL_ID"])
PUBLIC_URL = os.environ["PUBLIC_URL"].rstrip("/")
PORT = int(os.environ.get("PORT", "8080"))
KEEP = 30 * 24 * 3600

db = sqlite3.connect("handy.db")
db.executescript("""
CREATE TABLE IF NOT EXISTS users(id INTEGER PRIMARY KEY, token TEXT UNIQUE);
CREATE TABLE IF NOT EXISTS threads(a INTEGER, b INTEGER, thread INTEGER UNIQUE, PRIMARY KEY(a,b));
CREATE TABLE IF NOT EXISTS events(seq INTEGER PRIMARY KEY AUTOINCREMENT, user INTEGER, data TEXT, time REAL);
""")

codes = {}   # code -> (user_id, gueltig_bis)
calls = {}   # call_id -> dict
recent = {}  # user_id -> Zeitpunkte der letzten Anfragen
lock = asyncio.Lock()

intents = discord.Intents.default()
intents.members = True
intents.message_content = True
client = discord.Client(intents=intents, allowed_mentions=discord.AllowedMentions.none())
tree = app_commands.CommandTree(client)


def digest(token):
    return hashlib.sha256(token.encode()).hexdigest()


def linked(user_id):
    return db.execute("SELECT 1 FROM users WHERE id=?", (user_id,)).fetchone() is not None


def push(user_id, **event):
    event["time"] = int(time.time() * 1000)
    with db:
        db.execute("INSERT INTO events(user,data,time) VALUES(?,?,?)", (user_id, json.dumps(event), time.time()))


def guild():
    return client.get_guild(GUILD_ID)


def member(user_id):
    return guild().get_member(user_id)


def remove_link(user_id):
    with db:
        db.execute("DELETE FROM users WHERE id=?", (user_id,))
        db.execute("DELETE FROM events WHERE user=?", (user_id,))


@tree.command(name="link", description="Handy mit deinem Konto verknuepfen", guild=discord.Object(GUILD_ID))
async def link(interaction: discord.Interaction):
    code = secrets.token_hex(4).upper()
    codes[code] = (interaction.user.id, time.time() + 600)
    await interaction.response.send_message(
        f"Adresse: `{PUBLIC_URL}`\nCode: `{code}` (10 Minuten gueltig, nicht weitergeben)", ephemeral=True)


@tree.command(name="unlink", description="Verknuepfung aufheben", guild=discord.Object(GUILD_ID))
async def unlink(interaction: discord.Interaction):
    remove_link(interaction.user.id)
    await interaction.response.send_message("Getrennt.", ephemeral=True)


async def get_thread(x, y):
    a, b = sorted((x, y))
    async with lock:
        row = db.execute("SELECT thread FROM threads WHERE a=? AND b=?", (a, b)).fetchone()
        if row:
            try:
                return guild().get_thread(row[0]) or await client.fetch_channel(row[0])
            except discord.NotFound:
                pass
        parent = guild().get_channel(CHANNEL_ID)
        thread = await parent.create_thread(
            name=f"Handy: {member(a).display_name} & {member(b).display_name}"[:100],
            type=discord.ChannelType.private_thread, invitable=False)
        await thread.add_user(member(a))
        await thread.add_user(member(b))
        with db:
            db.execute("INSERT OR REPLACE INTO threads VALUES(?,?,?)", (a, b, thread.id))
        return thread


@client.event
async def on_message(message):
    if message.author.bot:
        return
    row = db.execute("SELECT a,b FROM threads WHERE thread=?", (message.channel.id,)).fetchone()
    if not row or message.author.id not in row:
        return
    other = row[0] if message.author.id == row[1] else row[1]
    text = message.clean_content or "[Anhang]"
    for user, peer, mine in ((message.author.id, other, True), (other, message.author.id, False)):
        if linked(user):
            push(user, type="msg", peer=str(peer), mine=mine, text=text[:500])


# ---------- Anrufe ----------

async def end_call(call_id, reason):
    call = calls.pop(call_id, None)
    if not call:
        return
    for user in (call["from"], call["to"]):
        push(user, type="call_end", call_id=call_id, reason=reason)
    channel = guild().get_channel(call["channel"])
    if channel:
        await channel.delete()


@client.event
async def on_voice_state_update(_member, before, after):
    for call_id, call in list(calls.items()):
        if before.channel and before.channel.id == call["channel"] and not before.channel.members and call["joined"]:
            await end_call(call_id, "aufgelegt")
        elif after.channel and after.channel.id == call["channel"]:
            call["joined"] = True


async def cleanup():
    await client.wait_until_ready()
    while not client.is_closed():
        now = time.time()
        for call_id, call in list(calls.items()):
            channel = guild().get_channel(call["channel"])
            empty = not channel or not channel.members
            if empty and now - call["start"] > (300 if call["accepted"] else 60):
                await end_call(call_id, "nicht beantwortet")
        with db:
            db.execute("DELETE FROM events WHERE time<?", (now - KEEP,))
        await asyncio.sleep(10)


# ---------- HTTP fuer die Mod ----------

def error(status, text):
    return web.json_response({"error": text}, status=status)


def auth(request):
    header = request.headers.get("Authorization", "")
    row = db.execute("SELECT id FROM users WHERE token=?", (digest(header.removeprefix("Bearer ")),)).fetchone()
    if not row or not client.is_ready() or not member(row[0]):
        return None
    return row[0]


def too_fast(user, limit=20, window=30):
    now = time.time()
    times = [t for t in recent.get(user, []) if now - t < window]
    recent[user] = times + [now]
    return len(times) >= limit


link_tries = []


async def http_link(request):
    now = time.time()
    link_tries[:] = [t for t in link_tries if now - t < 60] + [now]
    if len(link_tries) > 30:
        return error(429, "Zu viele Versuche")
    body = await request.json()
    user, until = codes.pop(str(body.get("code", "")).upper(), (None, 0))
    if not user or until < now or not client.is_ready() or not member(user):
        return error(403, "Code ungueltig")
    token = secrets.token_urlsafe(32)
    remove_link(user)
    with db:
        db.execute("INSERT INTO users VALUES(?,?)", (user, digest(token)))
    return web.json_response({"token": token, "name": member(user).display_name})


async def http_unlink(request):
    user = auth(request)
    if not user:
        return error(401, "Nicht verbunden")
    remove_link(user)
    return web.json_response({})


async def http_sync(request):
    user = auth(request)
    if not user:
        return error(401, "Bitte neu verbinden")
    since = int(request.query.get("since", "0"))
    with db:
        db.execute("DELETE FROM events WHERE user=? AND seq<=?", (user, since))  # bestaetigt
    events = [dict(json.loads(d), seq=s) for s, d in
              db.execute("SELECT seq,data FROM events WHERE user=? ORDER BY seq LIMIT 200", (user,))]
    contacts = [{"id": str(i), "name": member(i).display_name}
                for (i,) in db.execute("SELECT id FROM users") if i != user and member(i)]
    contacts.sort(key=lambda c: c["name"].lower())
    return web.json_response({"contacts": contacts, "events": events})


async def target(request):
    user = auth(request)
    if not user:
        return None, None, None, error(401, "Bitte neu verbinden")
    if too_fast(user):
        return None, None, None, error(429, "Langsamer bitte")
    body = await request.json()
    to = int(body.get("to", 0))
    if to == user or not linked(to) or not member(to):
        return None, None, None, error(404, "Kontakt nicht verbunden")
    return user, to, body, None


async def http_send(request):
    user, to, body, failed = await target(request)
    if failed:
        return failed
    text = str(body.get("text", "")).strip()[:500]
    if not text:
        return error(400, "Leer")
    thread = await get_thread(user, to)
    name = discord.utils.escape_markdown(member(user).display_name)
    await thread.send(f"**{name}:** {discord.utils.escape_markdown(text)}")
    push(user, type="msg", peer=str(to), mine=True, text=text)
    push(to, type="msg", peer=str(user), mine=False, text=text)
    return web.json_response({})


async def http_call(request):
    user, to, _, failed = await target(request)
    if failed:
        return failed
    if any(user in (c["from"], c["to"]) or to in (c["from"], c["to"]) for c in calls.values()):
        return error(409, "Besetzt")
    allow = discord.PermissionOverwrite(view_channel=True, connect=True, speak=True)
    overwrites = {
        guild().default_role: discord.PermissionOverwrite(view_channel=False),
        guild().me: discord.PermissionOverwrite(view_channel=True, connect=True, manage_channels=True),
        member(user): allow,
        member(to): allow,
    }
    channel = await guild().create_voice_channel(
        "Anruf", overwrites=overwrites, category=guild().get_channel(CHANNEL_ID).category)
    call_id = secrets.token_hex(8)
    calls[call_id] = {"from": user, "to": to, "channel": channel.id, "start": time.time(),
                      "accepted": False, "joined": False}
    push(to, type="call", call_id=call_id, **{"from": member(user).display_name}, url=channel.jump_url)
    thread = await get_thread(user, to)
    await thread.send(f"{member(to).mention} \N{TELEPHONE RECEIVER} Anruf: {channel.mention}",
                      allowed_mentions=discord.AllowedMentions(users=[member(to)]))
    return web.json_response({"call_id": call_id, "url": channel.jump_url})


async def http_answer(request):
    user = auth(request)
    if not user:
        return error(401, "Bitte neu verbinden")
    body = await request.json()
    call_id = str(body.get("call_id", ""))
    call = calls.get(call_id)
    if not call or user not in (call["from"], call["to"]):
        return error(404, "Anruf ist vorbei")
    if body.get("accept") is True and user == call["to"]:
        call["accepted"] = True
        call["start"] = time.time()
        push(call["from"], type="call_accepted", call_id=call_id)
    else:
        await end_call(call_id, "abgelehnt" if user == call["to"] else "aufgelegt")
    return web.json_response({})


async def main():
    app = web.Application(client_max_size=8192)
    app.add_routes([web.post("/link", http_link), web.post("/unlink", http_unlink), web.get("/sync", http_sync),
                    web.post("/send", http_send), web.post("/call", http_call),
                    web.post("/call/answer", http_answer)])
    runner = web.AppRunner(app)
    await runner.setup()
    await web.TCPSite(runner, "0.0.0.0", PORT).start()

    async def setup_hook():
        await tree.sync(guild=discord.Object(GUILD_ID))
        client.cleanup_task = asyncio.create_task(cleanup())

    client.setup_hook = setup_hook
    discord.utils.setup_logging()
    async with client:
        await client.start(TOKEN)


asyncio.run(main())
