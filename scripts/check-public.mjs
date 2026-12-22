// Local staged-file audit. Uses Git's index, not the possibly different working tree.
import { execFileSync } from 'node:child_process'
import { createHash } from 'node:crypto'
import { existsSync, mkdirSync, writeFileSync } from 'node:fs'
import { basename, dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'
import { TextDecoder } from 'node:util'

const root = dirname(dirname(fileURLToPath(import.meta.url)))
const git = (args, input) => execFileSync('git', args, {
  cwd: root, input, windowsHide: true, maxBuffer: 32 * 1024 * 1024,
})
const text = (...args) => git(args).toString('utf8').trim()
const fail = message => { throw new Error(message) }
const digest = bytes => createHash('sha256').update(bytes).digest('hex')
const web = existsSync(join(root, 'package.json'))
const project = web ? 'pet-web' : 'pet-server'
const common = /^(?:\.gitignore|\.gitattributes|\.githooks\/pre-commit|LICENSE|NOTICE\.md|README\.md|scripts\/check-public\.mjs)$/
const frontend = /^(?:index\.html|package(?:-lock)?\.json|tsconfig\.json|(?:vite\.config|hatch-assets)\.ts|licenses\/gameplay\.txt|src\/[\w./-]+\.(?:vue|ts|json)|scripts\/[\w./-]+\.(?:ts|mjs|cjs|json))$/
const backend = /^(?:pom\.xml|\.mvn\/central-settings\.xml|src\/(?:main|test)\/java\/[\w/]+\.java|src\/main\/resources\/(?:application(?:-local|-postgres)?\.properties|db\/migration\/V\d+__[\w-]+\.sql))$/
const rules = [
  ['私钥或访问令牌', /-----BEGIN (?:[A-Z0-9 ]+ )?PRIVATE KEY|(?:AKIA|ASIA)[A-Z0-9]{16}|gh[pousr]_[\w]{28,}|github_pat_[\w]{30,}|(?:sk|pk)[-_](?:live[-_])?[\w-]{24,}\b|\bAIza[\w-]{32,}|xox[baprs]-[\w-]{16,}|(?:eyJ[\w-]{10,}\.){2}[\w-]{8,}|\bnpm_[a-z0-9]{30,}|Bearer\s+[A-Za-z0-9._-]{16,}/i],
  ['明文配置', /^\s*(?:[\w.-]*[._-])?(?:password|passwd|secret|api[._-]?key|access[._-]?token|auth[._-]?token|private[._-]?key)\s*[:=]\s*(?!\s|\$\{[A-Z0-9_]+\}\s*$)[^\s]+/i],
  ['凭据字面量', /(?:["']|\b)(?:password|passwd|secret|api[-_]?key|access[-_]?token|auth[-_]?token)["']?\s*[:=]\s*["'][^'"\s]{5,}["']|<(?:password|privateKey|passphrase)>[^<]+<|:\/\/[^/\s"<>]+:[^/\s"<>]+@/i],
  ['本机路径', /\b[A-Za-z]:[\\/]Users[\\/]|\/(?:home|Users)\/[a-z0-9._-]+\//i],
  ['非回环 IP', /(?<![\d.])(?!(?:127\.0\.0\.1|0\.0\.0\.0)\b)(?:(?:25[0-5]|2[0-4]\d|[01]?\d?\d)\.){3}(?:25[0-5]|2[0-4]\d|[01]?\d?\d)(?![\d.])/],
  ['内嵌资源', /data:[\w+./-]+;base64,[A-Za-z0-9+/]{32,}|^version https:\/\/git-lfs\.github\.com\//],
]

// Public JSON snapshots are intentionally pinned. Review content before updating this file.
function audit() {
  if (text('rev-parse', '--show-prefix')) fail('请在独立的 ' + project + ' 仓库中执行。')
  const index = git(['ls-files', '--stage', '-z']).toString().split('\0').filter(Boolean)
  const entries = index.map(entry => {
    const match = /^100(?:644|755) ([0-9a-f]+) 0\t([^\r\n\t]+)$/.exec(entry)
    if (!match) fail('暂存区含链接、子模块、异常路径或未解决的冲突。')
    const [, hash, name] = match
    if (!common.test(name) && !(web ? frontend : backend).test(name)) fail('未批准的路径 ' + name)
    if (/(?:^|\/)(?:private|pet-assets|node_modules|credentials|secrets?|.*\.local)(?:[/.]|$)/i.test(name)) fail('本地文件 ' + name)
    return { hash, name }
  })
  if (!entries.length) fail('暂存区为空。')
  const ignored = git(['ls-files', '-ci', '--exclude-per-directory=.gitignore', '-z']).toString().split('\0').filter(Boolean)
  if (ignored.length) fail('暂存区含被忽略的文件 ' + ignored.join(', '))
  const hashes = entries.map(record => record.hash + '\n').join('')
  const batch = git(['cat-file', '--batch'], hashes)
  const decoder = new TextDecoder('utf-8', { fatal: true })
  const files = new Map()
  let pos = 0
  for (const { hash, name } of entries) {
    const end = batch.indexOf(10, pos)
    const [id, type, size] = batch.subarray(pos, end).toString().split(' ')
    if (id !== hash || type !== 'blob' || !(Number(size) <= 2_000_000)) fail('无法安全读取 ' + name)
    const bytes = batch.subarray(end + 1, end + 1 + Number(size))
    pos = end + 2 + Number(size)
    if (bytes.includes(0)) fail('二进制内容 ' + name)
    const body = decoder.decode(bytes)
    for (const [i, line] of body.split(/\r?\n/).entries()) {
      if (name.endsWith('.ts') && /^\s*password\??:\s*string\s*;?\s*$/.test(line)) continue
      for (const [reason, re] of rules) {
        if (re.test(line)) fail(reason + ' ' + name + ' 第 ' + (i + 1) + ' 行')
      }
    }
    files.set(name, body)
  }
  for (const name of ['LICENSE', 'NOTICE.md', '.githooks/pre-commit', 'scripts/check-public.mjs']) {
    if (!files.get(name)) fail('缺少 ' + name)
  }
  if (web) {
    const approved = JSON.parse(files.get('scripts/public-content.json') || '{}')
    if (!approved['src/classic-speech.ts'] || !approved['src/data/exam.json']) fail('缺少公开内容基线。')
    for (const name of files.keys()) {
      if (/^(?:src|scripts)\/.*\.json$/.test(name) && name !== 'scripts/public-content.json' && !Object.hasOwn(approved, name)) {
        fail('未登记的内容表 ' + name)
      }
    }
    for (const [name, sha] of Object.entries(approved)) {
      const body = files.get(name)
      if (!body || digest(body.replaceAll('\r\n', '\n')) !== sha) fail('请先复核公开版内容变更 ' + name)
    }
  }
  console.log('PASS ' + project + ' · ' + entries.length + ' 个暂存文件')
}
function archive() {
  if (text('status', '--porcelain', '--untracked-files=all')) fail('请先提交已审核变更，发行只读取当前提交。')
  const commit = text('rev-parse', '--verify', 'HEAD')
  const label = project + '-public-source-' + commit.slice(0, 12)
  const dir = resolve(root, '..', 'releases', 'public', project)
  const target = join(dir, label + '.zip')
  mkdirSync(dir, { recursive: true })
  if (existsSync(target) || existsSync(target + '.sha256')) fail('该提交已经打包。')
  const bytes = git(['archive', '--format=zip', '--prefix=' + label + '/', commit])
  writeFileSync(target, bytes, { flag: 'wx' })
  writeFileSync(target + '.sha256', digest(bytes) + '  ' + basename(target) + '\n', { flag: 'wx' })
  console.log('Public source ' + target)
}
try {
  audit()
  if (process.argv.includes('--archive')) archive()
} catch (err) {
  console.error('提交或发行检查未通过。' + err.message)
  process.exitCode = 1
}
