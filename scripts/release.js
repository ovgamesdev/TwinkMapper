/* eslint-disable no-undef */
// Релиз приложения на GitHub без Actions: тесты, подписанный APK, тег, описание.
//   node scripts/release.js 1.1 [--notes "текст" | --notes-file файл] [--draft] [--dry-run]
const { execFileSync } = require('node:child_process');
const { copyFileSync, existsSync, mkdirSync, readFileSync, rmSync, writeFileSync } = require('node:fs');
const { join, resolve } = require('node:path');

const PROJECT_ROOT = resolve(__dirname, '..');

function run(cmd, args, options = {}) {
  execFileSync(cmd, args, { cwd: PROJECT_ROOT, stdio: 'inherit', ...options });
}

function read(cmd, args) {
  return execFileSync(cmd, args, {
    cwd: PROJECT_ROOT,
    encoding: 'utf8',
    stdio: ['ignore', 'pipe', 'pipe'],
  }).trim();
}

function fail(message) {
  throw new Error(message);
}

function parseArgs(argv) {
  const args = { version: null, notes: null, draft: false, dryRun: false };
  for (let i = 0; i < argv.length; i++) {
    const a = argv[i];
    if (a === '--draft') args.draft = true;
    else if (a === '--dry-run') args.dryRun = true;
    else if (a === '--notes') args.notes = argv[++i] ?? fail('После --notes нужен текст');
    else if (a === '--notes-file') args.notes = readFileSync(resolve(argv[++i]), 'utf8');
    else if (!args.version && !a.startsWith('-')) args.version = a.replace(/^v/, '');
    else fail(`Непонятный аргумент: ${a}`);
  }
  return args;
}

function compareVersions(a, b) {
  const x = a.replace(/^v/, '').split('.').map(Number);
  const y = b.replace(/^v/, '').split('.').map(Number);
  for (let i = 0; i < 3; i++) {
    const d = (x[i] || 0) - (y[i] || 0);
    if (d) return d;
  }
  return 0;
}

/** Проверки до сборки, чтобы не ждать её зря. */
function preflight(version, dryRun) {
  if (dryRun) return;
  try {
    read('gh', ['auth', 'status']);
  } catch {
    fail('Нужен GitHub CLI с входом: winget install GitHub.cli, затем gh auth login');
  }
  if (read('git', ['status', '--porcelain'])) {
    fail('Есть незакоммиченные изменения: релиз должен соответствовать коммиту');
  }
  read('git', ['fetch', '--tags']);
  const same = read('git', ['tag']).split('\n').some(
    t => /^v\d/.test(t) && compareVersions(t, version) === 0,
  );
  if (same) fail(`Тег версии ${version} уже есть`);
}

/** «Что нового»: свой текст или заголовки коммитов после предыдущей версии. */
function changes(version, notes) {
  if (notes) return notes.trim();
  const previous = read('git', ['tag', '--merged', 'HEAD'])
    .split('\n')
    .filter(t => /^v\d+\.\d+(\.\d+)?$/.test(t) && compareVersions(t, version) < 0)
    .sort(compareVersions)
    .pop();
  if (!previous) return 'Первый релиз.';
  const log = read('git', ['log', '--no-merges', '--format=- %s', `${previous}..HEAD`]);
  return log || `Изменений после ${previous} нет.`;
}

/** Версия старше последней публикуется без пометки Latest, иначе приложение увидит её как свежую. */
function publish(version, files, notes, draft) {
  const tag = `v${version}`;
  const releases = JSON.parse(
    read('gh', ['release', 'list', '--exclude-drafts', '--exclude-pre-releases',
      '--limit', '100', '--json', 'tagName']),
  );
  const latest = !releases.some(r => compareVersions(r.tagName, version) > 0);
  const notesFile = join(PROJECT_ROOT, 'out', 'notes.md');
  writeFileSync(notesFile, notes);
  run('git', ['push', 'origin', 'HEAD']);
  run('gh', ['release', 'create', tag, ...files,
    '--target', read('git', ['rev-parse', 'HEAD']),
    '--title', tag, '--notes-file', notesFile,
    draft ? '--draft' : `--latest=${latest}`]);
}

function gradle(...tasks) {
  if (process.platform === 'win32') run('cmd', ['/c', 'gradlew.bat', ...tasks]);
  else run('sh', ['gradlew', ...tasks]);
}

function notesFor(version, apk, text) {
  return `## Что нового
${text}

## Установка
Скачайте \`${apk}\` и откройте на телефоне (Android 9 или новее). Разрешите установку из этого источника, если система спросит.

Поверх прежней версии ставится без потери лент и карт. Если Twink Mapper уже установлен, обновление появится внизу вкладки «Лента».

Прошивка ленты: https://github.com/ovgamesdev/GyverTwink/releases
`;
}

function main() {
  const { version, notes, draft, dryRun } = parseArgs(process.argv.slice(2));
  if (!/^\d+\.\d+(\.\d+)?$/.test(version ?? '')) {
    fail('Укажите версию: node scripts/release.js 1.1');
  }
  preflight(version, dryRun);
  const text = changes(version, notes);

  const gradleFile = join(PROJECT_ROOT, 'app', 'build.gradle.kts');
  const original = readFileSync(gradleFile, 'utf8');
  const code = original.match(/versionCode = (\d+)/);
  const name = original.match(/versionName = "([^"]+)"/);
  if (!code || !name) fail('Не нашёл versionCode / versionName в app/build.gradle.kts');
  const bump = name[1] !== version;

  const outputs = join(PROJECT_ROOT, 'app', 'build', 'outputs');
  const built = join(outputs, 'apk', 'release', 'app-release.apk');
  const out = join(PROJECT_ROOT, 'out');
  const apk = `TwinkMapper-${version}.apk`;
  let committed = false;
  try {
    if (bump) {
      writeFileSync(gradleFile, original
        .replace(code[0], `versionCode = ${Number(code[1]) + 1}`)
        .replace(name[0], `versionName = "${version}"`));
    }
    // чтобы не выложить APK от прошлой сборки
    rmSync(join(outputs, 'apk', 'release'), { recursive: true, force: true });
    gradle('test', 'assembleRelease');
    if (!existsSync(built)) {
      fail('Нет подписанного APK: проверьте TWINK_KEYSTORE и TWINK_PASSWORD в gradle.properties');
    }

    rmSync(out, { recursive: true, force: true });
    mkdirSync(out);
    copyFileSync(built, join(out, apk));
    const files = [join(out, apk)];
    const mapping = join(outputs, 'mapping', 'release', 'mapping.txt');
    if (existsSync(mapping)) {
      const copy = join(out, `mapping-${version}.txt`);
      copyFileSync(mapping, copy);
      files.push(copy);
    }
    const body = notesFor(version, apk, text);

    if (dryRun) {
      writeFileSync(join(out, 'notes.md'), body);
      console.log(`\nПробный прогон: файлы и описание в ${out}, ничего не опубликовано.`);
      return;
    }
    if (bump) {
      run('git', ['commit', '-m', `chore(release): v${version}`, '--', 'app/build.gradle.kts']);
      committed = true;
    }
    publish(version, files, body, draft);
    console.log(`\n✅ Релиз v${version} опубликован`);
  } finally {
    // не дошли до коммита - версия в проекте остаётся прежней
    if (bump && !committed) writeFileSync(gradleFile, original);
  }
}

try {
  main();
} catch (err) {
  console.error(`❌ ${err.message}`);
  process.exitCode = 1;
}
