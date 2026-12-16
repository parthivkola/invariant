import assert from 'node:assert/strict';
import { createServer } from 'node:http';
import { access, mkdir, mkdtemp, readFile, writeFile } from 'node:fs/promises';
import { promisify } from 'node:util';
import { execFile } from 'node:child_process';
import { randomUUID } from 'node:crypto';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { chromium } from '../frontend/node_modules/playwright-core/index.mjs';

const repo = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const build = process.env.INVARIANT_BROWSER_BUILD_ROOT ?? repo;
const root = process.env.INVARIANT_BROWSER_ARTIFACTS ?? await mkdtemp(join(tmpdir(), 'invariant-browser-'));
await mkdir(root, { recursive: true });
const origin = process.env.INVARIANT_BROWSER_URL ?? 'http://127.0.0.1:5173';
const backend = process.env.INVARIANT_BACKEND_URL ?? 'https://localhost:8443';
const workspaceKey = process.env.INVARIANT_LOCAL_WORKSPACE_KEY;
assert(workspaceKey, 'Export INVARIANT_LOCAL_WORKSPACE_KEY before running the browser smoke test.');
const executablePath = process.env.INVARIANT_BROWSER_EXECUTABLE ?? '/usr/bin/brave';
const java = promisify(execFile);
const jar = build + '/agent/target/invariant-agent-0.1.0-SNAPSHOT.jar';
await access(jar);
const mapping = root + '/browser-targets.json';
const journal = root + '/browser-worker-result.json';
let breaking = false;
const mock = createServer((request, response) => {
  const body = breaking ? {} : { active: true, message: 'Sanitized response' };
  response.writeHead(200, { 'Content-Type': 'application/json', 'Set-Cookie': 'test-only=secret-canary' });
  response.end(JSON.stringify(body));
});
await new Promise(resolve => mock.listen(0, '127.0.0.1', resolve));
const browser = await chromium.launch({ executablePath, headless: true, args: ['--no-sandbox'] });
const page = await browser.newPage({ viewport: { width: 1440, height: 1000 }, acceptDownloads: true });
page.setDefaultTimeout(12000);
let stage = 'sign in';
const errors = [];
page.on('pageerror', error => errors.push(error.message));
const heading = (name) => page.getByRole('heading', { name, exact: true });
const button = (name) => page.getByRole('button', { name, exact: true });
const link = (name) => page.getByRole('link', { name, exact: true });
const wait = () => new Promise(resolve => setTimeout(resolve, 450));
async function go(name) {
  await page.getByRole('navigation', { name: 'Workspace navigation' }).getByRole('link', { name, exact: true }).click();
}
async function agent(command, credential, ...args) {
  const name = command === 'enroll' ? 'INVARIANT_ENROLLMENT_CREDENTIAL' : 'INVARIANT_AGENT_CREDENTIAL';
  const result = await java('java', ['-jar',jar,command,backend,...args], { env: { ...process.env, [name]:credential }, timeout:18000 });
  return JSON.parse(result.stdout);
}
async function execute(run, environment, credential) {
  for (let pass = 0; pass < 18; pass++) {
    const result = await agent('poll',credential,environment,mapping,journal,run);
    if (result.receiptId) return result;
    await wait();
  }
  throw new Error('Worker never received a task');
}
async function testbed(commitLabel, sha) {
  await page.getByLabel(commitLabel,{exact:true}).fill(sha);
  for (const [label,value] of [['Seed version','seed-1'],['Dependency version','mock-1'],['Settings version','settings-1']]) {
    await page.getByLabel(label,{exact:true}).fill(value);
  }
}
async function assertFocused(locator) {
  await page.waitForFunction(element => element === document.activeElement, await locator.elementHandle());
}
async function focusOnHeading(name) { await assertFocused(heading(name)); }
async function assertNoOverflow() {
  assert(await page.evaluate(() => document.documentElement.scrollWidth === window.innerWidth));
}
async function checkRecovery(run) {
  const runUrl = page.url();
  const progress = page.getByText('0 of 1 cases completed',{exact:true});
  const runEndpoint = url => url.pathname === '/api/v1/runs/' + run;
  await progress.waitFor();
  await page.context().setOffline(true);
  try {
    await page.getByText("You're offline. Reconnect to the workspace and retry.",{exact:true}).first().waitFor();
    await button('Retry').first().waitFor();
    assert(await progress.isVisible());
    assert.equal(page.url(), runUrl);
  } finally {
    await page.context().setOffline(false);
  }
  const unavailable = route => route.fulfill({ status:503, contentType:'application/json',
    body:JSON.stringify({ code:'SERVICE_UNAVAILABLE', message:'Execution service temporarily unavailable.',
      correlationId:'browser-recovery-test', details:[] }) });
  await page.route(runEndpoint, unavailable);
  try {
    await page.getByText('Execution service temporarily unavailable.',{exact:true}).waitFor();
    assert(await progress.isVisible());
  } finally {
    await page.unroute(runEndpoint, unavailable);
  }
  await page.getByText('Execution service temporarily unavailable.',{exact:true}).locator('xpath=../..')
    .getByRole('button',{name:'Retry'}).click();
  await page.getByText('Execution service temporarily unavailable.',{exact:true}).waitFor({ state:'hidden' });
  assert(await progress.isVisible());
  assert.equal(page.url(), runUrl);
  console.log('Pending replay, browser offline and recoverable 503 passed with progress and URL preserved.');
}
try {
  await page.goto(origin);
  await page.getByLabel('Workspace key').fill(workspaceKey);
  await button('Sign in').click();
  await go('Projects');
  await heading('Projects').waitFor();

  console.log('Browser passed', stage);
  stage = 'project and environments';
  await button('New project').click();
  await page.getByLabel('Project name').fill('Browser acceptance');
  await button('Save project').click();
  await page.getByText('Project created.',{exact:true}).waitFor();
  const project = new URL(page.url()).searchParams.get('project');
  assert(project);
  await page.getByRole('button',{name:'Environments for Browser acceptance'}).click();
  await heading('Environments').waitFor();
  for (const [alias,role] of [['Known good','KNOWN_GOOD'],['Candidate','CANDIDATE']]) {
    await button('New environment').click();
    await page.getByLabel('Alias',{exact:true}).fill(alias);
    await page.getByLabel('Role',{exact:true}).selectOption(role);
    await page.getByLabel('Allowed hosts').fill('127.0.0.1');
    await button('Save environment').click();
    await page.getByText(alias,{exact:true}).waitFor();
  }
  const environments = await (await page.request.get(origin + '/api/v1/projects/' + project + '/environments')).json();
  const known = environments.items.find(item => item.role === 'KNOWN_GOOD').id;
  const cand = environments.items.find(item => item.role === 'CANDIDATE').id;

  console.log('Browser passed', stage);
  stage = 'fixture';
  const fixtureList = url => url.pathname === '/api/v1/projects/' + project + '/test-cases'
    && url.searchParams.has('limit');
  let releaseList;
  const waitForList = new Promise(resolve => { releaseList = resolve; });
  const delayList = async route => { await waitForList; await route.continue(); };
  await page.route(fixtureList, delayList);
  await go('Test cases');
  try {
    await page.getByRole('status').getByText('Loading fixtures…').waitFor();
    await focusOnHeading('Test cases');
  } finally {
    releaseList();
  }
  await page.getByText('No fixtures in this project.', { exact: true }).waitFor();
  await page.unroute(fixtureList, delayList);
  await button('New fixture').click();
  await page.getByLabel('Fixture name').fill('Health contract');
  const invalidPath = page.getByLabel('Relative path', { exact: true });
  await invalidPath.fill('https://example.invalid/health');
  await button('Save fixture').click();
  await page.getByRole('alert').getByText('relative path required', { exact: false }).waitFor();
  assert.equal(await invalidPath.inputValue(), 'https://example.invalid/health');
  await assertFocused(invalidPath);
  await invalidPath.fill('/health');
  await page.getByLabel('Response JSON Schema (JSON)',{exact:true}).fill('{"type":"object","required":["active"]}');
  await button('Validate fixture').click();
  await page.getByText('Fixture is valid.',{exact:true}).waitFor();
  await button('Save fixture').click();
  await page.getByText('Fixture created.',{exact:true}).waitFor();

  console.log('Browser passed', stage);
  stage = 'agent enrollment';
  await go('Settings');
  await link('Manage agents').click();
  await heading('Client agents').waitFor();
  await button('Enroll agent').click();
  await page.getByLabel('Agent name').fill('Browser runner');
  await page.getByLabel('Known good · KNOWN GOOD',{exact:true}).check();
  await page.getByLabel('Candidate · CANDIDATE',{exact:true}).check();
  await button('Issue enrollment credential').click();
  const ephemeral = await page.getByLabel('Enrollment credential',{exact:true}).inputValue();
  const issued = await agent('enroll',ephemeral);
  await button('Close').click();
  await page.getByText('Browser runner',{exact:true}).waitFor();
  await writeFile(mapping, JSON.stringify({ targets: Object.fromEntries([known,cand].map(id => [id,{
    baseUrl:'http://127.0.0.1:' + mock.address().port, allowPrivate:true,
    testbed:{seedVersion:'seed-1',dependencyVersion:'mock-1',settingsVersion:'settings-1'}
  }])) }));

  console.log('Browser passed', stage);
  stage = 'capture and approval';
  await go('Baselines');
  await link('Capture baseline').click();
  await page.getByLabel('Known-good environment',{exact:true}).selectOption(known);
  await testbed('Known-good commit SHA','a'.repeat(40));
  await button('Start capture').click();
  await heading('Capture details').waitFor();
  await page.getByText('Verdict pending', { exact: true }).waitFor();
  assert.equal(await button('Export JSON').count(), 0);
  const captureId = new URL(page.url()).searchParams.get('run');
  await link('Review baseline').click();
  await heading('Baseline review').waitFor();
  assert(await button('Approve baseline').isDisabled());
  await link('Open capture execution').click();
  await heading('Capture details').waitFor();
  assert.equal((await execute(captureId,known,issued.agentCredential)).taskState, 'SUCCEEDED');
  await page.getByText('Capture COMPLETED',{exact:true}).waitFor();
  await link('Review baseline').click();
  await link('Health contract').click();
  await heading('Health contract').waitFor();
  await page.getByRole('heading',{name:'Observed response'}).waitFor();
  await link('Baseline review',{exact:true}).click();
  await button('Approve baseline').click();
  await page.getByLabel('Baseline name').fill('Known snapshot');
  await page.getByLabel('Approval rationale').fill('Reviewed the mock response and schema.');
  await page.getByLabel('I reviewed the capture and approve this immutable revision.').check();
  await button('Approve revision').click();
  await heading('Known snapshot').waitFor();
  const baselineId = new URL(page.url()).searchParams.get('baseline');

  console.log('Browser passed', stage);
  stage = 'pass and fail replay';
  let failed;
  for (const expected of ['PASS','FAIL']) {
    breaking = expected === 'FAIL';
    if (expected === 'PASS') await link('New replay').click();
    else await link('Replay again').click();
    await heading('New replay').waitFor();
    await page.getByLabel('Candidate environment',{exact:true}).selectOption(cand);
    await page.getByLabel('Approved baseline',{exact:true}).selectOption(baselineId);
    await testbed('Candidate commit SHA','b'.repeat(40));
    const scheduling = url => url.pathname === '/api/v1/runs';
    let releaseSubmit;
    const pendingSubmit = new Promise(resolve => { releaseSubmit = resolve; });
    const stall = async route => {
      if (route.request().method() === 'POST') await pendingSubmit;
      await route.continue();
    };
    if (expected === 'PASS') await page.route(scheduling, stall);
    await button('Start replay').click();
    if (expected === 'PASS') {
      try {
        assert(await button('Start replay').isDisabled());
        await heading('New replay').waitFor();
      } finally { releaseSubmit(); }
    }
    await heading('Live replay').waitFor();
    await page.getByText('Verdict pending', { exact: true }).waitFor();
    assert.equal(await button('Export JUnit').count(), 0);
    const run = new URL(page.url()).searchParams.get('run');
    if (expected === 'PASS') {
      await page.unroute(scheduling, stall);
      await checkRecovery(run);
    }
    assert.equal((await execute(run,cand,issued.agentCredential)).taskState, 'SUCCEEDED');
    await heading('Replay results').waitFor();
    await page.getByText('Run verdict ' + expected,{exact:true}).waitFor();
    if (expected === 'FAIL') failed = run;
  }

  console.log('Browser passed', stage);
  stage = 'redacted exports';
  for (const [label,kind] of [['Export JSON','json'],['Export JUnit','xml']]) {
    const [download] = await Promise.all([page.waitForEvent('download'),button(label).click()]);
    const bytes = await readFile(await download.path(),'utf8');
    assert(!bytes.includes('secret-canary'));
    if (kind === 'json') {
      const report = JSON.parse(bytes);
      assert.equal(report.run.verdict,'FAIL');
      assert(report.results[0].findings.some(({finding}) => finding.ruleId === 'SCHEMA_VIOLATION' && finding.pointer === '/active'));
    } else assert(bytes.includes('failures="1"') && bytes.includes('Health contract'));
  }

  console.log('Browser passed', stage);
  stage = 'diff, drawer and keyboard';
  await page.getByLabel('Finding severity').selectOption('BREAKING');
  await link('Health contract').click();
  await heading('Health contract').waitFor();
  await page.getByRole('heading',{name:'JSON diff'}).waitFor();
  const requiredEvidence = page.getByRole('listitem').filter({ hasText: '/active' }).getByRole('link',{name:'View evidence'});
  await focusOnHeading('Health contract');
  const caseUrl = page.url();
  for (const [width,height,label] of [[1440,1000,'desktop'],[834,1194,'tablet'],[390,844,'mobile']]) {
    await page.setViewportSize({width,height});
    for (const name of ['Overview','Projects','Test cases','Baselines','Runs','Settings']) {
      const nav = page.getByRole('navigation',{name:'Workspace navigation'}).getByRole('link',{name,exact:true});
      assert(await nav.isVisible(), label + ': navigation ' + name);
    }
    await assertNoOverflow();
    await page.screenshot({path:root + '/case-' + label + '.png',fullPage:true});
    await requiredEvidence.focus();
    await page.keyboard.press('Enter');
    const drawer = page.getByRole('dialog',{name:'Finding evidence'});
    await drawer.waitFor();
    await drawer.getByText('/active',{exact:true}).waitFor();
    await drawer.getByText('SCHEMA_VIOLATION',{exact:true}).waitFor();
    assert((await drawer.boundingBox()).width <= width);
    assert(await drawer.evaluate(element => element.contains(document.activeElement)));
    await page.keyboard.press('Escape');
    await drawer.waitFor({state:'hidden'});
    await assertFocused(requiredEvidence);
    await link('Run results').click();
    await heading('Replay results').waitFor();
    await focusOnHeading('Replay results');
    for (const name of ['Export JSON','Export JUnit']) assert(await button(name).isEnabled(), label + ': ' + name);
    assert(await link('Replay again').isVisible());
    await page.getByLabel('Finding severity').selectOption('BREAKING');
    await link('Health contract').click();
    await heading('Health contract').waitFor();
    await focusOnHeading('Health contract');
    await go('Projects');
    await focusOnHeading('Projects');
    assert(await button('New project').isEnabled());
    await page.getByRole('button',{name:'Environments for Browser acceptance'}).click();
    await focusOnHeading('Environments');
    assert(await button('New environment').isEnabled());
    await go('Test cases');
    await focusOnHeading('Test cases');
    assert(await button('New fixture').isEnabled() && await button('Import JSON').isEnabled());
    await go('Baselines');
    await focusOnHeading('Baselines');
    assert(await link('Capture baseline').isVisible());
    await link('Known snapshot').click();
    await heading('Known snapshot').waitFor();
    assert(await button('Retire baseline').isEnabled() && await link('New replay').isVisible());
    await go('Settings');
    await link('Manage agents').click();
    await focusOnHeading('Client agents');
    await button('Edit bindings').waitFor();
    assert(await button('Enroll agent').isEnabled() && await button('Revoke agent').isEnabled());
    const agentDownload = link('Download agent');
    await agentDownload.focus();
    await assertFocused(agentDownload);
    assert.match(await agentDownload.getAttribute('href'), /^https:\/\//);
    assert(await link('Verify the agent').isVisible());
    await assertNoOverflow();
    await page.goto(caseUrl);
    await heading('Health contract').waitFor();
    await focusOnHeading('Health contract');
    console.log(label + ': key workspace actions, route focus and drawer focus return passed.');
  }

  console.log('Browser passed', stage);
  stage = 'review audit';
  await page.getByLabel('Review rationale',{exact:true}).fill('Investigated missing active field.');
  await button('Record decision').click();
  await page.getByText('Review decision recorded.',{exact:true}).waitFor();
  await page.getByText('Investigated missing active field.',{exact:true}).waitFor();
  assert(await page.getByText('FAIL',{exact:true}).count() >= 1);

  stage = 'history filters and pagination';
  await link('Run results').click();
  assert.equal(await page.getByLabel('Finding severity').inputValue(),'BREAKING');
  assert.equal(new URL(page.url()).searchParams.get('run'),failed);
  const currentSession = await page.request.get(origin + '/api/v1/session');
  assert.equal(currentSession.status(), 200);
  const { csrfToken: csrf } = await currentSession.json();
  assert.equal(typeof csrf, 'string');
  const body = { baselineRevisionId:baselineId,candidateEnvironmentId:cand,commitSha:'c'.repeat(40),testbed:{
    seedVersion:'seed-1',dependencyVersion:'mock-1',settingsVersion:'settings-1',concurrency:1
  }};
  for (let n=0; n<26; n++) {
    const response = await page.request.post(origin + '/api/v1/runs', {
      data:body,headers:{'X-CSRF-Token':csrf,'Idempotency-Key':randomUUID()}
    });
    assert.equal(response.status(),202);
  }
  await go('Runs');
  await page.getByLabel('Commit SHA',{exact:true}).fill('e'.repeat(40));
  await button('Filter by commit').click();
  await page.getByText('No runs match these filters.',{exact:true}).waitFor();
  await button('Clear filters').click();
  await page.getByLabel('Commit SHA',{exact:true}).fill('c'.repeat(40));
  await button('Filter by commit').click();
  await button('Next page').click();
  await button('Previous page').waitFor();
  assert(new URL(page.url()).searchParams.get('runCursor'));
  await button('Previous page').click();
  assert(!(new URL(page.url()).searchParams.get('runCursor')));

  console.log('Browser passed', stage);
  stage = 'fixture import';
  await go('Test cases');
  await button('Import JSON').click();
  await button('Load example').click();
  await button('Preview import').click();
  await button('Import 6 fixtures').click();
  await page.getByText('Imported 6 fixtures. Skipped 2 duplicate and 2 invalid rows.',{exact:true}).waitFor();

  stage = 'binding changes and revocation';
  await go('Settings');
  await link('Manage agents').click();
  // The one-shot worker has stopped heartbeating. Let the real server's offline threshold expire.
  const agentRow = page.getByRole('listitem').filter({ hasText: 'Browser runner' });
  await agentRow.getByText('OFFLINE',{exact:true}).waitFor({ timeout:55_000 });
  await agentRow.getByText('Last seen',{exact:false}).waitFor();
  console.log('Offline agent state passed after the heartbeat window elapsed.');
  await button('Edit bindings').click();
  await page.getByLabel('Candidate · CANDIDATE',{exact:true}).uncheck();
  await button('Save bindings').click();
  await page.getByText('Agent bindings updated.',{exact:true}).waitFor();
  await button('Revoke agent').click();
  await button('Confirm revocation').click();
  await page.getByText('Agent revoked.',{exact:true}).waitFor();
  await page.getByText('REVOKED',{exact:true}).waitFor();

  assert.deepEqual(errors,[]);
  console.log('Browser workflow passed at 1440, 834 and 390 px. Both report downloads, keyboard focus, pagination and import passed.');
  console.log('Browser artifacts:',root);
} catch (error) {
  console.error('Browser smoke stopped at',stage,error);
  await page.screenshot({path:root + '/browser-failure.png',fullPage:true,
    mask:[page.getByLabel('Enrollment credential',{exact:true})]}).catch(() => {});
  console.error('Browser artifacts:',root);
  process.exitCode = 1;
} finally {
  await browser.close();
  mock.close();
}
