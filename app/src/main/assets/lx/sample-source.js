/**
 * @name LX 协议示例（模拟）
 * @description Flyme Music 自写最小示例，仅演示 LX 自定义音源协议：返回模拟数据，不可实际播放。导入后默认不启用。
 * @version 1.0.0
 * @author Flyme Music
 * @homepage https://example.com/lx-sample
 *
 * 协议要点：
 * 1. 从 globalThis.lx 取 EVENT_NAMES / request / on / send
 * 2. on(EVENT_NAMES.request, handler)：handler 收到 { action, source, info }，返回 Promise
 *    - action=musicUrl，info={ type: 音质, musicInfo }，返回播放直链字符串
 *    - action=lyric，info={ musicInfo }，返回 { lyric, tlyric, rlyric, lxlyric }
 *    - action=pic，info={ musicInfo }，返回封面 URL 字符串
 *    - action=search（Flyme 扩展，LX 标准无此动作），info={ keyword, page, limit }，
 *      返回 [{ name, singer, albumName, interval, img, songmid, source }]
 * 3. 联网只能用 request(url, options, callback)，回调 (err, resp)，
 *    resp={ statusCode, statusMessage, headers, body }，JSON 响应 body 已解析
 * 4. 最后 send(EVENT_NAMES.inited, { sources }) 声明支持的平台/动作/音质
 */
'use strict'

const { EVENT_NAMES, request, on, send, utils } = globalThis.lx

const httpGetJson = (url) => new Promise((resolve, reject) => {
  request(url, { method: 'GET', timeout: 10000 }, (err, resp) => {
    if (err) return reject(err)
    if (resp.statusCode !== 200) return reject(new Error('HTTP ' + resp.statusCode))
    resolve(resp.body)
  })
})

on(EVENT_NAMES.request, async ({ action, source, info }) => {
  const musicInfo = info.musicInfo || {}
  switch (action) {
    case 'musicUrl': {
      // 演示 lx.request + utils.crypto.md5；真实脚本在这里请求自己的服务
      const sign = utils.crypto.md5(String(musicInfo.songmid) + ':' + info.type)
      const body = await httpGetJson(
        'https://example.com/lx-mock/musicUrl?songmid=' +
          encodeURIComponent(musicInfo.songmid) +
          '&type=' + encodeURIComponent(info.type) +
          '&sign=' + sign,
      ).catch(() => null)
      if (body && typeof body.url === 'string' && body.url) return body.url
      // 模拟直链（example.com 不提供音频，仅验证协议返回形状）
      return 'https://example.com/lx-mock/' + musicInfo.songmid + '-' + info.type + '.mp3'
    }
    case 'lyric':
      return {
        lyric: '[00:00.00]这是 LX 协议示例的模拟歌词\n[00:05.00]' + (musicInfo.name || ''),
        tlyric: '',
        rlyric: '',
        lxlyric: '',
      }
    case 'pic':
      return 'https://example.com/lx-mock/cover-' + musicInfo.songmid + '.jpg'
    case 'search':
      return [{
        name: info.keyword + '（示例结果）',
        singer: '示例歌手',
        albumName: '示例专辑',
        interval: '03:30',
        img: 'https://example.com/lx-mock/cover-demo.jpg',
        songmid: 'demo-' + info.keyword,
        source: source,
      }]
    default:
      throw new Error('不支持的动作：' + action)
  }
})

send(EVENT_NAMES.inited, {
  sources: {
    wy: {
      name: '示例·网易云（模拟）',
      type: 'music',
      actions: ['musicUrl', 'lyric', 'pic', 'search'],
      qualitys: ['128k', '320k', 'flac'],
    },
  },
})
