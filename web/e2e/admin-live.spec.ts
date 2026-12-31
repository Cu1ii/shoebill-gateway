import fs from 'node:fs';
import http from 'node:http';
import type { AddressInfo } from 'node:net';
import path from 'node:path';
import { expect, test, type Page } from '@playwright/test';

const LIVE_URL = process.env.PLAYWRIGHT_LIVE_URL;
const GATEWAY_URL = process.env.PLAYWRIGHT_GATEWAY_URL || LIVE_URL || 'http://127.0.0.1:18120';
const ADMIN_TOKEN = process.env.PLAYWRIGHT_ADMIN_TOKEN || 'pw-live-admin-token';

interface RecordedUpstreamCall {
  path: string;
  authorization: string;
  model: string;
  stream: boolean;
  bodyRaw: string;
}

/**
 * Optionally loads a real redacted reply from local-corpus/codex_replies.jsonl
 * when available locally; falls back cleanly to a deterministic mock answer otherwise.
 */
function loadReplyExcerpt(): string {
  const corpusPath = path.resolve(process.cwd(), '../local-corpus/codex_replies.jsonl');
  if (fs.existsSync(corpusPath)) {
    try {
      const fd = fs.openSync(corpusPath, 'r');
      const buf = Buffer.alloc(65_536);
      const bytesRead = fs.readSync(fd, buf, 0, buf.length, 0);
      fs.closeSync(fd);
      const lines = buf
        .subarray(0, bytesRead)
        .toString('utf8')
        .split('\n')
        .filter((l) => l.trim().startsWith('{'));
      for (const line of lines) {
        const parsed = JSON.parse(line) as { text?: string; reply?: string };
        const candidate = (parsed.text ?? parsed.reply ?? '').trim();
        if (candidate.length >= 24 && candidate.length <= 400) {
          return candidate;
        }
      }
    } catch {
      // Fall back to deterministic reply
    }
  }
  return 'Shoebill Playwright Live E2E verified reply — dual-key isolation OK.';
}

async function selectRadixOption(page: Page, triggerAriaLabel: string, optionName: string) {
  await page.getByRole('combobox', { name: triggerAriaLabel }).click();
  await page.getByRole('option', { name: optionName, exact: true }).click();
}

test.describe.serial('Shoebill Full-Stack Live UI E2E (Headless Chromium ↔ Real Gateway)', () => {
  test.skip(
    !LIVE_URL,
    'Set PLAYWRIGHT_LIVE_URL (or run scripts/run_playwright_live.sh) to execute live full-stack UI E2E tests.',
  );

  const runSuffix = `${Date.now().toString(36).slice(-6)}`;
  const providerName = `pw-live-provider-${runSuffix}`;
  const upstreamKeyPlain = `sk-pw-upstream-real-9001-${runSuffix}`;
  const upstreamKeyTail = upstreamKeyPlain.slice(-4);
  const modelCode = `pw-live-model-${runSuffix}`;
  const groupName = `pw-live-group-${runSuffix}`;
  const username = `pw_live_user_${runSuffix}`;
  const keyName = `pw-live-key-${runSuffix}`;
  const expectedReply = `[PW-LIVE-${runSuffix}] ${loadReplyExcerpt()}`;

  let mockServer: http.Server | null = null;
  let mockUpstreamBaseUrl = '';
  const upstreamCalls: RecordedUpstreamCall[] = [];
  let issuedGatewayKey = '';

  test.beforeAll(async () => {
    mockServer = http.createServer((req, res) => {
      const chunks: Buffer[] = [];
      req.on('data', (c) => chunks.push(Buffer.from(c)));
      req.on('end', () => {
        const bodyRaw = Buffer.concat(chunks).toString('utf8');
        let parsed: { model?: string; stream?: boolean } = {};
        try {
          parsed = JSON.parse(bodyRaw) as { model?: string; stream?: boolean };
        } catch {
          // ignore
        }

        const auth = String(req.headers.authorization || '');
        upstreamCalls.push({
          path: req.url || '',
          authorization: auth,
          model: parsed.model || '',
          stream: Boolean(parsed.stream),
          bodyRaw,
        });

        const promptTokens = 1000;
        const completionTokens = 500;

        if (parsed.stream) {
          res.writeHead(200, {
            'Content-Type': 'text/event-stream; charset=utf-8',
            'Cache-Control': 'no-cache',
            Connection: 'keep-alive',
          });
          const mid = Math.max(1, Math.floor(expectedReply.length / 2));
          const part1 = expectedReply.slice(0, mid);
          const part2 = expectedReply.slice(mid);
          const chunk1 = {
            id: `chatcmpl-pw-sse-${runSuffix}`,
            object: 'chat.completion.chunk',
            model: parsed.model || 'mock/pw-gpt',
            choices: [{ index: 0, delta: { role: 'assistant', content: part1 }, finish_reason: null }],
          };
          const chunk2 = {
            id: `chatcmpl-pw-sse-${runSuffix}`,
            object: 'chat.completion.chunk',
            model: parsed.model || 'mock/pw-gpt',
            choices: [{ index: 0, delta: { content: part2 }, finish_reason: 'stop' }],
            usage: {
              prompt_tokens: promptTokens,
              completion_tokens: completionTokens,
              total_tokens: promptTokens + completionTokens,
            },
          };
          res.write(`data: ${JSON.stringify(chunk1)}\n\n`);
          res.write(`data: ${JSON.stringify(chunk2)}\n\n`);
          res.write('data: [DONE]\n\n');
          res.end();
          return;
        }

        res.writeHead(200, { 'Content-Type': 'application/json; charset=utf-8' });
        res.end(
          JSON.stringify({
            id: `chatcmpl-pw-json-${runSuffix}`,
            object: 'chat.completion',
            model: parsed.model || 'mock/pw-gpt',
            choices: [
              {
                index: 0,
                message: { role: 'assistant', content: expectedReply },
                finish_reason: 'stop',
              },
            ],
            usage: {
              prompt_tokens: promptTokens,
              completion_tokens: completionTokens,
              total_tokens: promptTokens + completionTokens,
            },
          }),
        );
      });
    });

    await new Promise<void>((resolve) => {
      mockServer!.listen(0, '127.0.0.1', () => resolve());
    });
    const addr = mockServer.address() as AddressInfo;
    mockUpstreamBaseUrl = `http://127.0.0.1:${addr.port}/v1`;
  });

  test.afterAll(async () => {
    if (mockServer) {
      await new Promise<void>((resolve) => mockServer!.close(() => resolve()));
      mockServer = null;
    }
  });

  test('L1: Real 401 (#100002) triggers AdminTokenModal, then authenticates against live gateway', async ({ page }) => {
    const pageErrors: string[] = [];
    page.on('pageerror', (err) => pageErrors.push(err.message));

    await page.goto('/');
    await page.evaluate(() => localStorage.removeItem('sb-admin-token'));
    await page.reload();

    // Backend returns 401 #100002 -> AdminTokenModal opens automatically
    const tokenDialog = page.getByRole('dialog', { name: '配置 ADMIN_TOKEN' });
    await expect(tokenDialog).toBeVisible();

    await tokenDialog.locator('#admin-token-input').fill(ADMIN_TOKEN);
    await tokenDialog.getByRole('button', { name: '确认更新' }).click();

    await expect(page.getByRole('button', { name: 'Token 已配置' })).toBeVisible();
    await expect(page.getByRole('heading', { level: 1, name: '限流大盘' })).toBeVisible();
    await expect(page.getByText(/实例在线/)).toBeVisible();

    expect(pageErrors).toEqual([]);
  });

  test('L2: Provision Provider, Upstream Key, Model, Group, Capacity, User & Gateway Key via Chromium UI', async ({
    page,
  }) => {
    const pageErrors: string[] = [];
    const server5xx: string[] = [];
    page.on('pageerror', (err) => pageErrors.push(err.message));
    page.on('response', (res) => {
      if (res.status() >= 500) server5xx.push(`${res.status()} ${res.url()}`);
    });

    await page.addInitScript((token) => {
      localStorage.setItem('sb-admin-token', token);
    }, ADMIN_TOKEN);

    // 1. Create Provider pointing to our live embedded mock upstream
    await page.goto('/#/providers');
    await expect(page.getByRole('heading', { level: 1, name: '供应商与模型' })).toBeVisible();

    await page.getByRole('button', { name: '+ 新建供应商' }).click();
    const providerDialog = page.getByRole('dialog', { name: '新建供应商' });
    await providerDialog.locator('#provider-name').fill(providerName);
    await providerDialog.locator('#provider-base-url').fill(mockUpstreamBaseUrl);
    await providerDialog.getByRole('button', { name: '保存' }).click();

    const providerCard = page
      .locator('section > div')
      .filter({ has: page.getByRole('heading', { level: 2, name: providerName, exact: true }) });
    await expect(providerCard).toBeVisible();

    // 2. Add upstream provider key and assert masked display (never plaintext)
    await providerCard.getByRole('button', { name: '+ 添加 Key' }).click();
    const addKeyDialog = page.getByRole('dialog', { name: '添加上游 Key' });
    await addKeyDialog.locator('#upstream-api-key').fill(upstreamKeyPlain);
    await addKeyDialog.getByRole('button', { name: '确认添加' }).click();

    await expect(providerCard).toContainText(`****${upstreamKeyTail}`);
    await expect(page.locator('body')).not.toContainText(upstreamKeyPlain);

    // 3. Create Model ($2/1M input, $8/1M output -> 1000 in + 500 out = $0.006000)
    await page.getByRole('button', { name: '+ 新建模型' }).click();
    const modelDrawer = page.getByRole('dialog', { name: '新建模型（容量与美元单价）' });
    await modelDrawer.locator('#model-code').fill(modelCode);
    await modelDrawer.locator('#upstream-model').fill('mock/pw-gpt');
    await selectRadixOption(page, '所属供应商', providerName);
    await modelDrawer.locator('#total-concurrency').fill('10');
    await modelDrawer.locator('#default-user-concurrency').fill('5');
    await modelDrawer.locator('#input-price-per-m').fill('2');
    await modelDrawer.locator('#cached-input-price-per-m').fill('0.5');
    await modelDrawer.locator('#output-price-per-m').fill('8');
    await modelDrawer.getByRole('button', { name: '保存模型配置' }).click();

    await expect(page.locator('table tbody tr', { hasText: modelCode })).toBeVisible();

    // 4. Create Group and allocate 100% of our new model to this group
    await page.getByRole('navigation', { name: '主导航' }).getByRole('button', { name: '用户组与容量' }).click();
    await expect(page.getByRole('heading', { level: 1, name: '用户组与容量' })).toBeVisible();

    await page.getByRole('button', { name: '新建用户组' }).click();
    const groupDialog = page.getByRole('dialog', { name: '新建用户组' });
    await groupDialog.locator('#group-name-input').fill(groupName);
    await groupDialog.getByRole('button', { name: '创建用户组' }).click();
    await expect(page.locator('table').first().locator('tbody tr', { hasText: groupName })).toBeVisible();

    await selectRadixOption(page, '选择要配置容量的模型', `${modelCode} (${providerName})`);
    const allocatorTable = page.locator('section table');
    const unmountedGroupRow = allocatorTable.locator('tbody tr', { hasText: groupName });
    await unmountedGroupRow.getByRole('button', { name: '添加' }).click();

    const mountedGroupRow = allocatorTable.locator('tbody tr', { hasText: groupName });
    const pctInput = mountedGroupRow.locator('input[type="text"]');
    await pctInput.fill('100');
    await pctInput.blur();
    await page.getByRole('button', { name: '保存容量配置' }).click();
    await expect(page.getByText('容量配置已保存')).toBeVisible();
    await expect(page.locator('table').first().locator('tbody tr', { hasText: groupName })).toContainText(
      `${modelCode}(100%)`,
    );

    // 5. Create User and issue real gateway sb-sk-... API Key
    await page.getByRole('navigation', { name: '主导航' }).getByRole('button', { name: '用户 / Key / 额度' }).click();
    await expect(page.getByRole('heading', { level: 1, name: '用户 / Key / 额度' })).toBeVisible();

    await page.getByRole('button', { name: '+ 新建用户' }).click();
    const userDialog = page.getByRole('dialog', { name: '新建用户' });
    await userDialog.locator('#user-username').fill(username);
    await selectRadixOption(page, '所属用户组', groupName);
    await userDialog.locator('#user-quota-limit').fill('10');
    await userDialog.getByRole('button', { name: '保存' }).click();

    const userRow = page.locator('tbody tr', { hasText: username }).first();
    await expect(userRow).toBeVisible();

    await userRow.getByRole('button', { name: '签发 Key' }).click();
    const issueDialog = page.getByRole('dialog', { name: '签发网关 Key' });
    await issueDialog.locator('#issue-key-name').fill(keyName);
    await issueDialog.getByRole('button', { name: '确认签发' }).click();

    const secretDialog = page.getByRole('dialog', { name: '网关 Key 签发成功' });
    await expect(secretDialog).toBeVisible();
    issuedGatewayKey = ((await secretDialog.locator('code').first().textContent()) ?? '').trim();
    expect(issuedGatewayKey).toMatch(/^sb-sk-[A-Za-z0-9_-]+$/);

    await secretDialog.getByRole('button', { name: '我已保存，完成并关闭' }).click();
    await expect(page.locator('body')).not.toContainText(issuedGatewayKey);

    expect(pageErrors).toEqual([]);
    expect(server5xx).toEqual([]);
  });

  test('L3: Browser-created key drives real /v1/models & /v1/chat/completions (JSON+SSE) and appears in Records & Dashboard', async ({
    page,
    request,
  }) => {
    expect(issuedGatewayKey).toMatch(/^sb-sk-/);

    // Wait briefly if pubsub config reload is propagating
    await expect
      .poll(
        async () => {
          const r = await request.get(`${GATEWAY_URL}/v1/models`, {
            headers: { Authorization: `Bearer ${issuedGatewayKey}` },
          });
          if (r.status() !== 200) return false;
          const body = (await r.json()) as { data?: Array<{ id: string }> };
          return Boolean(body.data?.some((m) => m.id === modelCode));
        },
        { timeout: 10_000, message: 'GET /v1/models should expose browser-provisioned model' },
      )
      .toBe(true);

    // 1. Non-stream chat completion
    const jsonRes = await request.post(`${GATEWAY_URL}/v1/chat/completions`, {
      headers: {
        Authorization: `Bearer ${issuedGatewayKey}`,
        'Content-Type': 'application/json',
      },
      data: {
        model: modelCode,
        stream: false,
        messages: [{ role: 'user', content: 'Playwright live non-stream ping' }],
      },
    });
    expect(jsonRes.status()).toBe(200);
    const jsonBody = (await jsonRes.json()) as {
      choices: Array<{ message: { content: string } }>;
      usage: { prompt_tokens: number; completion_tokens: number };
    };
    expect(jsonBody.choices[0].message.content).toBe(expectedReply);
    expect(jsonBody.usage.prompt_tokens).toBe(1000);
    expect(jsonBody.usage.completion_tokens).toBe(500);

    // 2. SSE stream chat completion
    const sseRes = await request.post(`${GATEWAY_URL}/v1/chat/completions`, {
      headers: {
        Authorization: `Bearer ${issuedGatewayKey}`,
        'Content-Type': 'application/json',
      },
      data: {
        model: modelCode,
        stream: true,
        messages: [{ role: 'user', content: 'Playwright live SSE ping' }],
      },
    });
    expect(sseRes.status()).toBe(200);
    const sseText = await sseRes.text();
    let sseJoined = '';
    let sawDone = false;
    for (const rawLine of sseText.split('\n')) {
      const line = rawLine.trim();
      if (!line.startsWith('data:')) continue;
      const payload = line.slice('data:'.length).trim();
      if (payload === '[DONE]') {
        sawDone = true;
        continue;
      }
      const chunk = JSON.parse(payload) as { choices?: Array<{ delta?: { content?: string } }> };
      sseJoined += chunk.choices?.[0]?.delta?.content ?? '';
    }
    expect(sawDone).toBe(true);
    expect(sseJoined).toBe(expectedReply);

    // 3. Verify upstream received ONLY the provider upstream key and ZERO sb-sk-* leakage
    expect(upstreamCalls).toHaveLength(2);
    for (const call of upstreamCalls) {
      expect(call.authorization).toBe(`Bearer ${upstreamKeyPlain}`);
      expect(call.authorization).not.toContain('sb-sk-');
      expect(call.bodyRaw).not.toContain(issuedGatewayKey);
    }

    // 4. Open Records page in headless Chromium and wait for async MySQL UsageRecord flush
    await page.addInitScript((token) => {
      localStorage.setItem('sb-admin-token', token);
    }, ADMIN_TOKEN);
    await page.goto('/#/records');
    await page.getByLabel('关键字搜索').fill(username);

    await expect
      .poll(
        async () => {
          await page.getByRole('button', { name: '刷新' }).click();
          return await page.locator('tbody tr', { hasText: modelCode }).count();
        },
        { timeout: 15_000, intervals: [800, 1000, 1500] },
      )
      .toBeGreaterThanOrEqual(2);

    const recordRow = page.locator('tbody tr', { hasText: modelCode }).first();
    await expect(recordRow).toContainText(username);
    await expect(recordRow).toContainText('200');
    await expect(recordRow).toContainText('$0.0060');

    // Open single-call detail drawer and verify exact billing & zero prompt/reply leakage
    await recordRow.click();
    const drawer = page.getByRole('dialog', { name: '单次调用详情' });
    await expect(drawer).toBeVisible();
    await expect(drawer).toContainText('$0.006000');
    await expect(drawer).toContainText('1,000');
    await expect(drawer).toContainText('500');
    await expect(drawer).not.toContainText(expectedReply);
    await expect(drawer).not.toContainText(issuedGatewayKey);
    await drawer.getByRole('button', { name: '关闭', exact: true }).click();

    // 5. Verify Dashboard reflects the real traffic for our model
    await page.getByRole('navigation', { name: '主导航' }).getByRole('button', { name: '限流大盘' }).click();
    await selectRadixOption(page, '按模型筛选', modelCode);
    await expect(page.getByText('100.0%')).toBeVisible();
  });

  test('L4: UI disable/re-enable/delete of Key & User enforces immediate 401 (#100001) on real gateway', async ({
    page,
    request,
  }) => {
    await page.addInitScript((token) => {
      localStorage.setItem('sb-admin-token', token);
    }, ADMIN_TOKEN);
    await page.goto('/#/users-keys');

    await page.getByLabel('搜索用户名或 UID').fill(username);
    const userRow = page.locator('tbody tr', { hasText: username }).first();
    await expect(userRow).toBeVisible();

    // Expand keys if not already auto-expanded
    const expandBtn = userRow.getByRole('button', { name: /^(展开|收起)$/ });
    if ((await expandBtn.textContent())?.trim() === '展开') {
      await expandBtn.click();
    }
    const keyRow = page.locator('table table tbody tr', { hasText: keyName });
    await expect(keyRow).toBeVisible();

    // 1. Disable API Key via UI -> immediate 401 #100001 on both /v1/models and /v1/chat/completions
    await keyRow.getByRole('button', { name: '停用' }).click();
    await expect(keyRow).toContainText('disabled');

    await expect
      .poll(async () => {
        const res = await request.get(`${GATEWAY_URL}/v1/models`, {
          headers: { Authorization: `Bearer ${issuedGatewayKey}` },
        });
        return res.status();
      })
      .toBe(401);

    const disabledChat = await request.post(`${GATEWAY_URL}/v1/chat/completions`, {
      headers: {
        Authorization: `Bearer ${issuedGatewayKey}`,
        'Content-Type': 'application/json',
      },
      data: { model: modelCode, messages: [{ role: 'user', content: 'should reject' }] },
    });
    expect(disabledChat.status()).toBe(401);
    const disabledBody = (await disabledChat.json()) as { error: { code: string } };
    expect(disabledBody.error.code).toBe('100001');

    // 2. Re-enable API Key via UI -> immediate 200 recovery
    await keyRow.getByRole('button', { name: '启用' }).click();
    await expect(keyRow).toContainText('active');

    await expect
      .poll(async () => {
        const res = await request.get(`${GATEWAY_URL}/v1/models`, {
          headers: { Authorization: `Bearer ${issuedGatewayKey}` },
        });
        return res.status();
      })
      .toBe(200);

    // 3. Disable User via UI -> GET /v1/models MUST immediately return 401 #100001 (Defect #4 live UI regression)
    await userRow.getByRole('button', { name: '编辑额度' }).click();
    const editDialog = page.getByRole('dialog', { name: new RegExp(`编辑用户额度.*${username}`) });
    await selectRadixOption(page, '账号状态', '停用 (disabled)');
    await editDialog.getByRole('button', { name: '保存' }).click();
    await expect(userRow).toContainText('停用');

    await expect
      .poll(async () => {
        const res = await request.get(`${GATEWAY_URL}/v1/models`, {
          headers: { Authorization: `Bearer ${issuedGatewayKey}` },
        });
        return res.status();
      })
      .toBe(401);

    // Re-enable user
    await userRow.getByRole('button', { name: '编辑额度' }).click();
    await selectRadixOption(page, '账号状态', '启用 (active)');
    await editDialog.getByRole('button', { name: '保存' }).click();
    await expect(userRow).toContainText('启用');

    await expect
      .poll(async () => {
        const res = await request.get(`${GATEWAY_URL}/v1/models`, {
          headers: { Authorization: `Bearer ${issuedGatewayKey}` },
        });
        return res.status();
      })
      .toBe(200);

    // 4. Delete API Key via UI -> permanently 401 #100001
    await keyRow.getByRole('button', { name: '删除' }).click();
    const delDialog = page.getByRole('dialog', { name: '删除网关 Key' });
    await delDialog.getByRole('button', { name: '确认删除' }).click();
    await expect(page.locator('table table tbody tr', { hasText: keyName })).toHaveCount(0);

    await expect
      .poll(async () => {
        const res = await request.get(`${GATEWAY_URL}/v1/models`, {
          headers: { Authorization: `Bearer ${issuedGatewayKey}` },
        });
        return res.status();
      })
      .toBe(401);
  });
});
