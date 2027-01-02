import { expect, test, type Page } from '@playwright/test';

interface PageErrorGuard {
  assertClean: () => void;
}

function attachStrictErrorGuard(page: Page): PageErrorGuard {
  const consoleErrors: string[] = [];
  const pageErrors: string[] = [];
  const badResponses: string[] = [];

  page.on('console', (msg) => {
    if (msg.type() === 'error') {
      consoleErrors.push(msg.text());
    }
  });
  page.on('pageerror', (err) => {
    pageErrors.push(err.message);
  });
  page.on('response', (res) => {
    if (res.status() >= 400 && !res.url().endsWith('/favicon.ico')) {
      badResponses.push(`${res.status()} ${res.url()}`);
    }
  });

  return {
    assertClean() {
      expect(consoleErrors, 'Browser console errors').toEqual([]);
      expect(pageErrors, 'Uncaught page errors').toEqual([]);
      expect(badResponses, 'Unexpected HTTP >=400 responses').toEqual([]);
    },
  };
}

async function selectRadixOption(page: Page, triggerAriaLabel: string, optionName: string | RegExp) {
  await page.getByRole('combobox', { name: triggerAriaLabel }).click();
  await page.getByRole('option', { name: optionName, exact: typeof optionName === 'string' }).click();
}

test.describe('Shoebill Admin Console — Mock Mode Headless Chromium E2E', () => {
  test('M1: 7-view navigation, theme persistence, and Admin Token modal lifecycle', async ({ page }) => {
    const guard = attachStrictErrorGuard(page);
    await page.goto('/');

    // Default view is Dashboard
    await expect(page.getByRole('heading', { level: 1, name: '限流大盘' })).toBeVisible();

    // Traverse every primary nav view + Design System
    const navExpectations: Array<{ nav: string; heading: string; hash: string }> = [
      { nav: '额度监控', heading: '账号额度监控', hash: '#/account-quota' },
      { nav: '使用记录', heading: '使用记录', hash: '#/records' },
      { nav: '用户组与容量', heading: '用户组与容量', hash: '#/groups' },
      { nav: '供应商与模型', heading: '供应商与模型', hash: '#/providers' },
      { nav: '用户 / Key / 额度', heading: '用户 / Key / 额度', hash: '#/users-keys' },
      { nav: '系统设置', heading: '系统设置', hash: '#/settings' },
    ];

    for (const item of navExpectations) {
      await page.getByRole('navigation', { name: '主导航' }).getByRole('button', { name: item.nav }).click();
      await expect(page.getByRole('heading', { level: 1, name: item.heading })).toBeVisible();
      await expect(page).toHaveURL(new RegExp(`${item.hash.replace('/', '\\/')}$`));
    }

    // Design system toggle
    await page.getByRole('button', { name: '设计规范' }).click();
    await expect(page).toHaveURL(/#\/design-system$/);
    await expect(page.getByRole('tab', { name: 'Tokens & 语义色板' })).toBeVisible();

    // Switch to dark theme and verify persistence across reload
    await page.getByRole('button', { name: '深色' }).click();
    await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark');
    await page.reload();
    await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark');
    await page.getByRole('button', { name: '浅色' }).click();
    await expect(page.locator('html')).toHaveAttribute('data-theme', 'light');

    // Admin Token modal: configure -> verify localStorage & green pill -> clear
    await page.getByRole('button', { name: '内网免登' }).click();
    const tokenDialog = page.getByRole('dialog', { name: '配置 ADMIN_TOKEN' });
    await expect(tokenDialog).toBeVisible();
    await tokenDialog.locator('#admin-token-input').fill('mock-admin-secret-123');
    await tokenDialog.getByRole('button', { name: '确认更新' }).click();

    await expect(page.getByRole('button', { name: 'Token 已配置' })).toBeVisible();
    const storedToken = await page.evaluate(() => localStorage.getItem('sb-admin-token'));
    expect(storedToken).toBe('mock-admin-secret-123');

    await page.getByRole('button', { name: 'Token 已配置' }).click();
    await tokenDialog.getByRole('button', { name: '清除本地令牌' }).click();
    await expect(page.getByRole('button', { name: '内网免登' })).toBeVisible();

    guard.assertClean();
  });

  test('M2: Dashboard KPIs, time windows, polling pause, and drill-down to Records', async ({ page }) => {
    const guard = attachStrictErrorGuard(page);
    await page.goto('/#/dashboard');

    await expect(page.getByText('总请求量（1h）')).toBeVisible();
    await expect(page.getByText('PRD 成功率')).toBeVisible();
    await expect(page.getByText('触发限流')).toBeVisible();
    await expect(page.getByText('额度不足 (403)')).toBeVisible();
    await expect(page.getByText('执行时长 P99')).toBeVisible();
    await expect(page.getByText('周期花费 / 缓存')).toBeVisible();

    // SVG trend polylines rendered
    await expect(page.locator('svg polyline')).toHaveCount(5);

    // Switch time window 5m -> 24h -> 1h
    const winGroup = page.getByRole('group', { name: '趋势时间窗口' });
    await winGroup.getByRole('button', { name: '5m' }).click();
    await expect(page.getByText('总请求量（5m）')).toBeVisible();
    await winGroup.getByRole('button', { name: '24h' }).click();
    await expect(page.getByText('总请求量（24h）')).toBeVisible();
    await winGroup.getByRole('button', { name: '1h' }).click();
    await expect(page.getByText('总请求量（1h）')).toBeVisible();

    // Pause and resume 5s polling
    await page.getByRole('button', { name: '暂停轮询' }).click();
    await expect(page.getByText('轮询已暂停')).toBeVisible();
    await page.getByRole('button', { name: '恢复轮询' }).click();
    await expect(page.getByText(/5s 实时轮询/)).toBeVisible();

    // Drill-down from live users table to Records filtered by userId
    const zhangweiRow = page.locator('tbody tr', { hasText: 'zhangwei' }).first();
    await expect(zhangweiRow).toBeVisible();
    await zhangweiRow.getByRole('button', { name: '查看记录' }).click();

    await expect(page.getByRole('heading', { level: 1, name: '使用记录' })).toBeVisible();
    await expect(page.getByText('uid: 1024')).toBeVisible();
    await expect(page.locator('tbody tr').first()).toContainText('zhangwei');

    guard.assertClean();
  });

  test('M3: Groups CRUD, default group delete guard, and hard-isolation >100% capacity alert', async ({ page }) => {
    const guard = attachStrictErrorGuard(page);
    await page.goto('/#/groups');

    await expect(page.getByRole('heading', { level: 1, name: '用户组与容量' })).toBeVisible();

    // Default group is protected against deletion
    const defaultRow = page.locator('table').first().locator('tbody tr', { hasText: '默认组' }).first();
    await expect(defaultRow).toContainText('默认组 · 禁删');
    await expect(defaultRow.getByRole('button', { name: /禁止删除/ })).toBeDisabled();

    // Create a custom group
    await page.getByRole('button', { name: '新建用户组' }).click();
    const createDialog = page.getByRole('dialog', { name: '新建用户组' });
    await createDialog.locator('#group-name-input').fill('QA自动化测试组');
    await createDialog.getByRole('button', { name: '创建用户组' }).click();
    await expect(page.locator('table').first().locator('tbody tr', { hasText: 'QA自动化测试组' })).toBeVisible();

    // Allocator: claude-sonnet-4 starts at 100% (50 + 40 + 10); adding QA自动化测试组 triggers >100% alert
    const allocatorTable = page.locator('section table');
    const unmountedRow = allocatorTable.locator('tbody tr', { hasText: 'QA自动化测试组' });
    await unmountedRow.getByRole('button', { name: '添加' }).click();

    // Over-allocation alert appears and Save button is disabled
    await expect(page.getByRole('alert')).toContainText('容量超配危险告警');
    await expect(page.getByRole('alert')).toContainText('400002');
    const saveAllocBtn = page.getByRole('button', { name: '保存容量配置' });
    await expect(saveAllocBtn).toBeDisabled();

    // Reduce 算法实验组 from 40% to 30% -> total 95% <= 100%, Save becomes enabled
    const algoRow = allocatorTable.locator('tbody tr', { hasText: '算法实验组' });
    const algoPctInput = algoRow.locator('input[type="text"]');
    await algoPctInput.fill('30');
    await algoPctInput.blur();

    await expect(page.getByRole('alert')).toHaveCount(0);
    await expect(saveAllocBtn).toBeEnabled();
    await saveAllocBtn.click();

    // Verify group overview table now shows QA自动化测试组 mounted to gpt-5.2
    const groupRow = page.locator('table').first().locator('tbody tr', { hasText: 'QA自动化测试组' });
    await expect(groupRow).toContainText('gpt-5.2');

    // Delete the custom group
    await groupRow.getByRole('button', { name: '删除' }).click();
    const confirmDialog = page.getByRole('dialog', { name: /删除用户组「QA自动化测试组」/ });
    await confirmDialog.getByRole('button', { name: '确认删除' }).click();
    await expect(page.locator('table').first().locator('tbody tr', { hasText: 'QA自动化测试组' })).toHaveCount(0);

    guard.assertClean();
  });

  test('M4: Providers & Models CRUD, upstream key masking, and 400005 delete protection', async ({ page }) => {
    const guard = attachStrictErrorGuard(page);
    await page.goto('/#/providers');

    await expect(page.getByRole('heading', { level: 1, name: '供应商与模型' })).toBeVisible();

    // Create provider with supportsCancel toggled off
    await page.getByRole('button', { name: '+ 新建供应商' }).click();
    const providerDialog = page.getByRole('dialog', { name: '新建供应商' });
    await providerDialog.locator('#provider-name').fill('E2E Mock Provider');
    await providerDialog.locator('#provider-base-url').fill('http://127.0.0.1:18999/v1');
    await providerDialog.getByRole('switch', { name: '支持上游取消' }).click();
    await providerDialog.getByRole('button', { name: '保存' }).click();

    const providerCard = page
      .locator('section > div')
      .filter({ has: page.getByRole('heading', { level: 2, name: 'E2E Mock Provider', exact: true }) });
    await expect(providerCard).toBeVisible();
    await expect(providerCard).toContainText('不支持取消 · 后台续读');

    // Add upstream key and verify masking (plaintext never leaks into DOM)
    const rawUpstreamKey = 'sk-upstream-e2e-secret-9876';
    await providerCard.getByRole('button', { name: '+ 添加 API Key 账号' }).click();
    const keyDialog = page.getByRole('dialog', { name: '添加 API Key 账号' });
    await keyDialog.locator('#upstream-api-key').fill(rawUpstreamKey);
    await keyDialog.getByRole('button', { name: '确认添加' }).click();

    await expect(providerCard).toContainText('****9876');
    await expect(page.locator('body')).not.toContainText(rawUpstreamKey);

    // Toggle upstream key status off -> on
    const keySwitch = providerCard.getByRole('switch', { name: /切换账号 .* 启用状态/ });
    await keySwitch.click();
    await expect(providerCard).toContainText('0/1 可调度');
    await keySwitch.click();
    await expect(providerCard).toContainText('1/1 可调度');

    // Create model bound to E2E Mock Provider
    await page.getByRole('button', { name: '+ 新建模型' }).click();
    const modelDrawer = page.getByRole('dialog', { name: '新建供应商模型' });
    await modelDrawer.locator('#model-code').fill('e2e-model-v1');
    await modelDrawer.locator('#upstream-model').fill('mock/e2e-v1');
    await selectRadixOption(page, '所属供应商', /E2E Mock Provider/);
    await modelDrawer.locator('#input-price-per-m').fill('1.5');
    await modelDrawer.locator('#output-price-per-m').fill('6');
    await modelDrawer.getByRole('button', { name: '保存模型配置' }).click();

    const modelRow = page.locator('table tbody tr', { hasText: 'e2e-model-v1' });
    await expect(modelRow).toBeVisible();
    await expect(modelRow).toContainText('E2E Mock Provider');

    // Deleting provider with active model must be rejected with 400005 toast
    await providerCard.getByRole('button', { name: '删除' }).last().click();
    const delDialog = page.getByRole('dialog', { name: '删除供应商' });
    await delDialog.getByRole('button', { name: '确认删除' }).click();
    await expect(page.getByText(/受保护资源禁止删除 \(400005\)/)).toBeVisible();
    await expect(providerCard).toBeVisible();

    guard.assertClean();
  });

  test('M5: Users / Keys / Quota lifecycle and one-time plaintext SecretBox', async ({ page }) => {
    const guard = attachStrictErrorGuard(page);
    await page.goto('/#/users-keys');

    await expect(page.getByRole('heading', { level: 1, name: '用户 / Key / 额度' })).toBeVisible();

    // Create user
    await page.getByRole('button', { name: '+ 新建用户' }).click();
    const userDialog = page.getByRole('dialog', { name: '新建用户' });
    await userDialog.locator('#user-username').fill('e2e_tester');
    await selectRadixOption(page, '所属用户组', '研发核心组');
    await userDialog.locator('#user-quota-limit').fill('25');
    await userDialog.getByRole('button', { name: '保存' }).click();

    const userRow = page.locator('tbody tr', { hasText: 'e2e_tester' }).first();
    await expect(userRow).toBeVisible();
    await expect(userRow).toContainText('研发核心组');

    // Issue API Key -> verify one-time plaintext SecretBox modal
    await userRow.getByRole('button', { name: '签发 Key' }).click();
    const issueDialog = page.getByRole('dialog', { name: '签发网关 Key' });
    await issueDialog.locator('#issue-key-name').fill('playwright-key-1');
    await issueDialog.getByRole('button', { name: '确认签发' }).click();

    const secretDialog = page.getByRole('dialog', { name: '网关 Key 签发成功' });
    await expect(secretDialog).toBeVisible();
    await expect(secretDialog).toContainText('明文仅显示一次，关闭后不可找回');
    const plainKey = ((await secretDialog.locator('code').first().textContent()) ?? '').trim();
    expect(plainKey).toMatch(/^sb-sk-[A-Za-z0-9_-]+$/);
    await secretDialog.getByRole('button', { name: '我已保存，完成并关闭' }).click();
    await expect(secretDialog).toHaveCount(0);

    // Verify full plaintext is no longer rendered anywhere in the page DOM
    await expect(page.locator('body')).not.toContainText(plainKey);

    // Expand key list if not already expanded and verify prefix + toggle + delete
    const expandBtn = userRow.getByRole('button', { name: /展开|收起/ }).last();
    if ((await expandBtn.textContent())?.trim() === '展开') {
      await expandBtn.click();
    }
    const keyRow = page.locator('table table tbody tr', { hasText: 'playwright-key-1' });
    await expect(keyRow).toBeVisible();
    await expect(keyRow).toContainText('active');

    await keyRow.getByRole('button', { name: '停用' }).click();
    await expect(keyRow).toContainText('disabled');
    await keyRow.getByRole('button', { name: '启用' }).click();
    await expect(keyRow).toContainText('active');

    await keyRow.getByRole('button', { name: '删除' }).click();
    const deleteDialog = page.getByRole('dialog', { name: '删除网关 Key' });
    await deleteDialog.getByRole('button', { name: '确认删除' }).click();
    await expect(page.locator('table table tbody tr', { hasText: 'playwright-key-1' })).toHaveCount(0);

    // Search filter + quota window reset on linyue
    const searchInput = page.getByLabel('搜索用户名或 UID');
    await searchInput.fill('linyue');
    const linyueRow = page.locator('tbody tr', { hasText: 'linyue' }).first();
    await expect(linyueRow).toBeVisible();
    await linyueRow.getByRole('button', { name: '重置窗口' }).click();
    const resetDialog = page.getByRole('dialog', { name: '确认重置当前额度窗口' });
    await resetDialog.getByRole('button', { name: '确认重置' }).click();
    await expect(resetDialog).toHaveCount(0);

    guard.assertClean();
  });

  test('M6: Records multi-filter, detail drawer, and privacy contract verification', async ({ page }) => {
    const guard = attachStrictErrorGuard(page);
    await page.goto('/#/records');

    await expect(page.getByRole('heading', { level: 1, name: '使用记录' })).toBeVisible();

    // Keyword filter
    const searchInput = page.getByLabel('关键字搜索');
    await searchInput.fill('zhangwei');
    await expect(page.locator('tbody tr').first()).toContainText('zhangwei');

    // Reset and filter by rejected disposition
    await page.getByRole('button', { name: '重置' }).click();
    await selectRadixOption(page, '按处置结果筛选', '请求拒绝 (rejected)');
    const rejectedRow = page.locator('tbody tr', { hasText: 'linyue' }).first();
    await expect(rejectedRow).toBeVisible();
    await expect(rejectedRow).toContainText('403');
    await expect(rejectedRow).toContainText('100005');

    // Open detail drawer and verify metadata & privacy disclaimer
    await rejectedRow.click();
    const drawer = page.getByRole('dialog', { name: '单次调用详情' });
    await expect(drawer).toBeVisible();
    await expect(drawer).toContainText('prompt_tokens');
    await expect(drawer).toContainText('completion_tokens');
    await expect(drawer).toContainText('cost_usd');
    await expect(drawer).toContainText('code: "100005"');
    await expect(drawer).toContainText('不包含提示词（prompt）与模型回答正文');
    await drawer.getByRole('button', { name: '关闭', exact: true }).click();
    await expect(drawer).toHaveCount(0);

    guard.assertClean();
  });

  test('M7: Settings validation guard (#400001) and hot-reload save', async ({ page }) => {
    const guard = attachStrictErrorGuard(page);
    await page.goto('/#/settings');

    await expect(page.getByRole('heading', { level: 1, name: '系统设置' })).toBeVisible();
    const maxWaitInput = page.locator('#default_max_wait_seconds');
    await expect(maxWaitInput).toBeVisible();

    // Trigger range validation (> 600s)
    await maxWaitInput.fill('999');
    await maxWaitInput.blur();
    await expect(page.getByText('范围须为 1 ~ 600 秒')).toBeVisible();
    await page.getByRole('button', { name: '保存全部设置' }).click();
    await expect(page.getByText(/参数校验未通过 \(400 #400001\)/)).toBeVisible();

    // Fix invalid value and update QPS, then save
    await maxWaitInput.fill('45');
    await maxWaitInput.blur();
    const qpsInput = page.locator('#service_qps_limit');
    await qpsInput.fill('1200');
    await qpsInput.blur();
    await expect(page.getByText('有未保存更改')).toBeVisible();

    await page.getByRole('button', { name: '保存全部设置' }).click();
    await expect(page.getByText('已保存全部 13 项白名单设置')).toBeVisible();
    await expect(page.getByText('有未保存更改')).toHaveCount(0);

    guard.assertClean();
  });

  test('M8: Account Quota Dashboard (5h/1w/1m), provider+model & key breakdown, and quota Grafana URL setting', async ({
    page,
  }) => {
    const guard = attachStrictErrorGuard(page);
    await page.goto('/#/account-quota');

    await expect(page.getByRole('heading', { level: 1, name: '账号额度监控' })).toBeVisible();
    await expect(page.getByText('近 5 小时消耗')).toBeVisible();
    await expect(page.getByText('近 1 周消耗 (7d)')).toBeVisible();
    await expect(page.getByText('近 1 个月消耗 (30d)')).toBeVisible();
    await expect(page.getByText('供应商 + 模型 5h / 1w / 1m 额度总览')).toBeVisible();
    await expect(page.getByText('上游账号 Key（provider_key）消耗拆分')).toBeVisible();

    // Verify seed provider + model and provider_key entries appear
    await expect(page.locator('table').first()).toContainText('OpenAI API');
    await expect(page.locator('table').first()).toContainText('gpt-5.2');
    await expect(page.locator('table').nth(1)).toContainText('openai-prod-1');

    // Switch window 5h -> 1w -> 1m and trend mode Cost -> Tokens
    const winGroup = page.getByRole('group', { name: '额度趋势窗口' });
    await winGroup.getByRole('button', { name: '1w' }).click();
    await winGroup.getByRole('button', { name: '1m' }).click();
    const modeGroup = page.getByRole('group', { name: '趋势指标模式' });
    await modeGroup.getByRole('button', { name: 'Token 构成' }).click();
    await expect(page.locator('svg polyline')).toHaveCount(3);
    await modeGroup.getByRole('button', { name: 'USD 花费' }).click();
    await expect(page.locator('svg polyline')).toHaveCount(1);

    // Filter by provider
    await selectRadixOption(page, '按供应商筛选', 'Kimi Coding Plan');
    await expect(page.locator('table').first()).toContainText('kimi-for-coding');

    // Verify grafana_quota_embed_url setting validation & save
    await page.getByRole('button', { name: '去配置 Grafana' }).click();
    await expect(page.getByRole('heading', { level: 1, name: '系统设置' })).toBeVisible();
    const quotaUrlInput = page.locator('#grafana_quota_embed_url');
    await quotaUrlInput.fill('http://127.0.0.1:3000/d/shoebill-account-quota?kiosk');
    await page.getByRole('button', { name: '保存全部设置' }).click();
    await expect(page.getByText('已保存全部 13 项白名单设置')).toBeVisible();

    guard.assertClean();
  });
});
