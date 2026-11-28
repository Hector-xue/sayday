// 导出 / 导入备份（JSON 文件）：换手机、重装、网页版换设备都靠它。录音存档（recording、voice_diary）是二进制、体积大，不放进来
import { db, kvGet, kvSet } from './db'
import { mergeSnapshot, type Snapshot } from './sync'

const TABLES = ['kv', 'card', 'review_log', 'attempt', 'phoneme_stat', 'day', 'level_estimate', 'listen_log', 'chat', 'diary', 'speaking_test', 'writing', 'practice', 'work', 'passive_log']

async function snapshot(): Promise<string> {
  const out: Record<string, unknown> = { app: 'sayday', exported: new Date().toISOString() }
  for (const t of TABLES) out[t] = await db.all(`SELECT * FROM ${t}`)
  return JSON.stringify(out)
}

const tauri = () => (globalThis as any).__TAURI__?.core

/** App 里 WebView 不处理下载：交给原生插件写进系统“下载/Sayday”。replace = 覆盖这个 App 之前写的同名文件 */
async function saveNative(name: string, json: string, replace = false): Promise<string> {
  const u8 = new TextEncoder().encode(json)
  let bin = ''
  for (let i = 0; i < u8.length; i += 0x8000) bin += String.fromCharCode.apply(null, u8.subarray(i, i + 0x8000) as unknown as number[])
  const r = await tauri().invoke('plugin:sayday-infer|save_to_downloads', { name, mime: 'application/json', data: btoa(bin), replace })
  return r.path as string
}

/** 导出；返回给用户看的一句话 */
export async function exportBackup(): Promise<string> {
  const json = await snapshot()
  const name = `sayday-备份-${new Date().toISOString().slice(0, 10)}.json`
  if (tauri()) {
    try { const path = await saveNative(name, json); await kvSet('last_backup', Date.now()); return '已保存到 ' + path } catch (e) { return '导出失败：' + ((e as Error)?.message || e) }
  }
  const a = document.createElement('a')
  a.href = URL.createObjectURL(new Blob([json], { type: 'application/json' }))
  a.download = name
  a.click()
  await kvSet('last_backup', Date.now())
  return '已导出'
}

// ---------------- 自动备份（安卓 App） ----------------
// 学习记录只存在手机里：手机坏了、丢了、卸载重装，没导出过的就没了。
// 所以每天第一次打开 App、每做完一组，往“下载/Sayday/sayday-自动备份.json”写一份（覆盖同一个文件，不越攒越多）。
// “下载”目录卸载 App 也不删；重装后在欢迎页“导入备份文件”选它就能恢复。
// 保护：记录比上次自动备份少了一半以上（误清空、数据库坏了），先不覆盖——留着上一份好的
export const AUTO_BACKUP_NAME = 'sayday-自动备份.json'
export type AutoBackupState = { ts: number; cards: number; path: string; error: string }
const DAY = 20 * 3600_000 // 一天一次（留几个小时余量：每天差不多同一时间打开也能备上）

export const autoBackupState = () => kvGet<AutoBackupState | null>('auto_backup', null)

export async function autoBackup(force = false): Promise<AutoBackupState | null> {
  if (!tauri()) return null
  const last = await autoBackupState()
  if (!force && last?.ts && Date.now() - last.ts < DAY) return last
  const cards = (await db.one<{ n: number }>('SELECT COUNT(*) AS n FROM card'))?.n ?? 0
  if (!cards) return last
  if (last?.cards && cards < last.cards * 0.5) {
    const st = { ...last, error: `现在的词卡（${cards} 个）比上次备份（${last.cards} 个）少了一半多，没有覆盖上次的备份` }
    await kvSet('auto_backup', st)
    return st
  }
  let st: AutoBackupState
  try {
    const path = await saveNative(AUTO_BACKUP_NAME, await snapshot(), true)
    st = { ts: Date.now(), cards, path, error: '' }
  } catch (e) {
    st = { ts: last?.ts ?? 0, cards: last?.cards ?? 0, path: last?.path ?? '', error: '自动备份失败：' + ((e as Error)?.message || e) }
  }
  await kvSet('auto_backup', st)
  return st
}

/**
 * 导入：只认本 App 导出的表，先清空再写入，一个事务里完成（失败不留半套）。
 * ok = 写进去了（调用方重新载入）；msg 给用户看，空 = 用户取消
 */
export async function importBackup(file: File): Promise<{ ok: boolean; msg: string }> {
  let data: Record<string, unknown>
  try { data = JSON.parse(await file.text()) } catch { return { ok: false, msg: '不是有效的备份文件' } }
  // 浏览器插件导出的收词：按多设备合并的规则合进来，不覆盖现有记录
  if (data.app === 'sayday-clips') {
    const snap = data.snapshot as Snapshot
    const n = snap?.tables?.card?.length ?? 0
    if (!n) return { ok: false, msg: '这个文件里没有收的词' }
    try { await mergeSnapshot(snap) } catch (e) { return { ok: false, msg: '导入失败：' + ((e as Error).message || e) } }
    return { ok: true, msg: `收进 ${n} 个词（已有的没动），正在重新载入` }
  }
  if (data.app !== 'sayday') return { ok: false, msg: '这不是日日说的备份文件' }
  const tables = TABLES.filter((t) => Array.isArray(data[t]))
  const n = tables.reduce((s, t) => s + (data[t] as unknown[]).length, 0)
  if (!confirm(`用备份（${String(data.exported).slice(0, 10)}，共 ${n} 条记录）覆盖现在的学习记录？`)) return { ok: false, msg: '' }
  const items: { sql: string; params?: unknown[] }[] = []
  for (const t of tables) {
    items.push({ sql: `DELETE FROM ${t}` })
    const cols = await db.all<{ name: string }>(`PRAGMA table_info(${t})`)
    const ok = new Set(cols.map((c) => c.name))
    for (const row of data[t] as Record<string, unknown>[]) {
      const ks = Object.keys(row).filter((k) => ok.has(k))
      if (ks.length) items.push({ sql: `INSERT INTO ${t}(${ks.join(',')}) VALUES (${ks.map(() => '?').join(',')})`, params: ks.map((k) => row[k]) })
    }
  }
  try { await db.batch(items) } catch (e) { return { ok: false, msg: '导入失败：' + ((e as Error).message || e) } }
  return { ok: true, msg: '已恢复，正在重新载入' }
}
