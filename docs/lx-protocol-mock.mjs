#!/usr/bin/env node
/*
 * LX 自定义音源协议 mock 验证（开发自检，不进 APK）：
 * 用真实的 assets/lx/prelude.js + assets/lx/sample-source.js，
 * 在 Node 里模拟宿主桥（postMessage/callSync/lx.request 的 HTTP），
 * 走通 inited 握手与 musicUrl/lyric/pic/search 四个动作。
 *
 * 运行：node docs/lx-protocol-mock.mjs
 */
import { readFileSync } from 'node:fs'
import { createHash } from 'node:crypto'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'

const root = join(dirname(fileURLToPath(import.meta.url)), '..')
const prelude = readFileSync(join(root, 'app/src/main/assets/lx/prelude.js'), 'utf8')
  .replace('__LX_SCRIPT_INFO_JSON__', JSON.stringify({
    name: 'LX 协议示例（模拟）', description: '', version: '1.0.0',
    author: 'Flyme Music', homepage: '', rawScript: '',
  }))
  .replace('__LX_APP_VERSION__', '0.4.0')
const sample = readFileSync(join(root, 'app/src/main/assets/lx/sample-source.js'), 'utf8')

const messages = []
const results = new Map()
let inited = null

globalThis.__lxBridge = {
  postMessage(json) {
    const msg = JSON.parse(json)
    messages.push(msg)
    if (msg.type === 'inited') inited = msg.data
    if (msg.type === 'result') results.set(msg.data.id, msg.data)
    if (msg.type === 'http') {
      // 模拟宿主 lx.request：example.com 返回 JSON 直链
      const { reqId, url } = msg.data
      setTimeout(() => {
        globalThis.__lxHttpDone(reqId, null, {
          statusCode: 200,
          statusMessage: 'OK',
          headers: { 'content-type': 'application/json' },
          body: JSON.stringify({ url: 'https://example.com/mock-from-http.mp3', echo: url }),
          bodyIsJson: true,
        })
      }, 1)
    }
  },
  callSync(json) {
    const p = JSON.parse(json)
    if (p.op === 'md5') {
      const value = createHash('md5').update(p.data).digest('hex')
      return JSON.stringify({ ok: true, value })
    }
    return JSON.stringify({ ok: false, error: 'mock 未实现 ' + p.op })
  },
}

const assert = (cond, label) => {
  if (!cond) { console.error('FAIL:', label); process.exit(1) }
  console.log('ok -', label)
}
const tick = () => new Promise((r) => setTimeout(r, 20))

// 宿主注入顺序与 LxEngine 一致：prelude -> async IIFE 包裹用户脚本
eval(prelude)
await eval(`(async () => {\n${sample}\n})()`)
await tick()

assert(inited && inited.sources && inited.sources.wy, 'inited 握手声明 wy 源')
assert(inited.sources.wy.actions.includes('musicUrl'), '声明 musicUrl 动作')
assert(globalThis.lx.env === 'mobile', 'lx.env = mobile')
assert(globalThis.lx.currentScriptInfo.name.includes('示例'), 'currentScriptInfo 注入')

let seq = 0
async function dispatch(action, info) {
  const id = ++seq
  globalThis.__lxDispatch({ id, action, source: 'wy', info })
  for (let i = 0; i < 50 && !results.has(id); i++) await tick()
  const r = results.get(id)
  assert(r && r.ok, `${action} 返回 ok` + (r && !r.ok ? '：' + r.error : ''))
  return r.value
}

const musicInfo = { name: '测试歌', singer: '歌手', source: 'wy', songmid: '12345' }
const url = await dispatch('musicUrl', { type: '320k', musicInfo })
assert(url === 'https://example.com/mock-from-http.mp3', 'musicUrl 经 lx.request 拿到直链')

const lyric = await dispatch('lyric', { musicInfo })
assert(lyric.lyric.includes('模拟歌词'), 'lyric 返回 LRC 对象')

const pic = await dispatch('pic', { musicInfo })
assert(pic.startsWith('https://example.com/'), 'pic 返回封面 URL')

const list = await dispatch('search', { keyword: '周杰伦', page: 1, limit: 30 })
assert(Array.isArray(list) && list[0].songmid, 'search（扩展动作）返回歌曲数组')

// 沙箱旁路应被封
let fetchBlocked = false
try { globalThis.fetch('https://example.com') } catch { fetchBlocked = true }
assert(fetchBlocked, 'fetch 被沙箱封堵，只能用 lx.request')

console.log('\nLX 协议 mock 全部通过：inited/musicUrl/lyric/pic/search + 沙箱旁路封堵')
