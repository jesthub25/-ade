const fs = require('fs'), path = require('path'), { spawn } = require('child_process')
const [version, db] = process.argv.slice(2), dir = path.resolve('sunucu'), sleep = ms => new Promise(r => setTimeout(r, ms))
const headers = { 'User-Agent': 'jesthub25-iade-ci (https://github.com/jesthub25/-ade)' }
;(async () => {
  fs.mkdirSync(dir + '/plugins/RoseAC', { recursive: true }); fs.mkdirSync(dir + '/plugins/Iade', { recursive: true })
  const j = await (await fetch(`https://fill.papermc.io/v3/projects/paper/versions/${version}/builds/latest`, { headers })).json()
  fs.writeFileSync(dir + '/server.jar', Buffer.from(await (await fetch(j.downloads['server:default'].url, { headers })).arrayBuffer()))
  for (const f of fs.readdirSync('../jar')) fs.copyFileSync('../jar/' + f, dir + '/plugins/' + f)
  fs.writeFileSync(dir + '/eula.txt', 'eula=true\n')
  fs.writeFileSync(dir + '/server.properties', 'online-mode=false\nlevel-type=minecraft\\:flat\nspawn-protection=0\ndifficulty=peaceful\nspawn-monsters=false\nview-distance=4\nenforce-secure-profile=false\nconnection-throttle=-1\n')
  fs.writeFileSync(dir + '/bukkit.yml', 'settings:\n  connection-throttle: -1\n')
  let c = fs.readFileSync('../src/main/resources/config.yml', 'utf8').replace('tarama-araligi-saniye: 60', 'tarama-araligi-saniye: 10')
  if (process.env.ESKI) c = c.replace(/\n  roseac: true/, '')
  fs.writeFileSync(dir + '/plugins/Iade/config.yml', c)
  let r = fs.readFileSync('../roseac/src/main/resources/config.yml', 'utf8')
  if (db === 'mysql') r = r.replace('veritabani: sqlite', 'veritabani: mysql').replace('sifre: ""', 'sifre: "root"').replace('adres: localhost', 'adres: 127.0.0.1')
  r = r.replace(/yalnizca-bildirim: false/, 'yalnizca-bildirim: true')
  fs.writeFileSync(dir + '/plugins/RoseAC/config.yml', r)
  const p = spawn('java', ['-Xmx2G', '-Dfile.encoding=UTF-8', '-Dstdout.encoding=UTF-8', '-Dstdin.encoding=UTF-8', '-Dterminal.jline=false', '-Dterminal.ansi=false', '-jar', 'server.jar', 'nogui'], { cwd: dir })
  let rest = '', bad = -1, started = false, done = false; const errors = []
  const read = d => { const a = (rest + d).split(/\r?\n/); rest = a.pop(); for (const l of a) {
    console.log(l)
    if (/Done \(/.test(l)) started = true
    let m = l.match(/KONSOL> (.*)/); if (m) p.stdin.write(m[1] + '\n')
    m = l.match(/BITTI hata=(\d+)/); if (m) { bad = +m[1]; done = true }
    if (/\[Iade\]/.test(l) && /(WARN|ERROR|SEVERE)/.test(l)) errors.push(l)
  } }
  p.stdout.setEncoding('utf8').on('data', read); p.stderr.setEncoding('utf8').on('data', read)
  while (!started) await sleep(200)
  const bot = name => { if (done) return; const b = require('mineflayer').createBot({ host: '127.0.0.1', port: 25565, username: name, auth: 'offline', version }); b.on('error', () => {}); b.on('kicked', () => {}); b.once('end', () => setTimeout(() => bot(name), 2500)) }
  bot('Katil'); await sleep(1500); bot('Kurban'); await sleep(3000)
  p.stdin.write('deneme\n')
  const end = Date.now() + 12 * 60000
  while (!done && Date.now() < end && p.exitCode === null) await sleep(300)
  p.stdin.write('stop\n'); const e2 = Date.now() + 60000
  while (p.exitCode === null && Date.now() < e2) await sleep(300)
  console.log('KAPANIS kodu=' + p.exitCode); console.log('IADE UYARILARI ' + errors.length); errors.forEach(x => console.log('  UYARI ' + x))
  process.exit(bad === 0 ? 0 : 1)
})().catch(e => { console.error(e); process.exit(2) })
