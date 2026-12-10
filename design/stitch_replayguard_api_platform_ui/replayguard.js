(() => {
  const { screen } = document.body.dataset;
  const params = new URLSearchParams(location.search);
  const main = document.querySelector('main');
  if (!main) return;

  const sectionNames = ['Overview', 'Projects', 'Test Cases', 'Baselines', 'Runs', 'Settings'];
  const activeSections = {
    '01': 0, '02': 1, '03': 1, '04': 2, '05': 2, '06': 3, '07': 3,
    '08': 4, '09': 4, '10': 4, '11': 4, '12': 5, '13': 4, '14': 0,
    '15': 2, '16': 3, '17': 4, '18': 4,
  };

  document.querySelectorAll('nav[aria-label="Primary navigation"]').forEach(nav => {
    [...nav.querySelectorAll('a')].forEach((item, index) => {
      item.setAttribute('aria-label', sectionNames[index]);
      if (index === activeSections[screen]) item.setAttribute('aria-current', 'page');
      else item.removeAttribute('aria-current');
    });
  });

  const statusIcons = {
    PASS: 'check_circle', APPROVED: 'check_circle', VALID: 'check_circle',
    FAIL: 'cancel', BREAKING: 'error', ERROR: 'error', INVALID: 'error',
    WARNING: 'warning', INCONCLUSIVE: 'help', INFO: 'info',
    RUNNING: 'sync', QUEUED: 'schedule', DRAFT: 'edit_document',
  };
  for (const badge of main.querySelectorAll('span')) {
    const status = badge.textContent.trim().match(/^(?:VERDICT:\s*)?(PASS|APPROVED|VALID|FAIL|BREAKING|ERROR|INVALID|WARNING|INCONCLUSIVE|INFO|RUNNING|QUEUED|DRAFT)\b/);
    if (!status || badge.children.length || !/surface/.test(badge.className)) continue;
    const icon = document.createElement('span');
    icon.className = 'material-symbols-outlined rg-status-icon';
    icon.setAttribute('aria-hidden', 'true');
    icon.textContent = statusIcons[status[1]];
    badge.prepend(icon, ' ');
  }

  const banner = document.createElement('p');
  banner.className = 'rg-note rg-preview';
  banner.textContent = 'Design preview · sample data';
  main.prepend(banner);

  function notice(message) {
    banner.textContent = message;
    banner.setAttribute('role', 'status');
    banner.scrollIntoView({ block: 'nearest' });
  }

  if (params.get('mode') === 'new' && ['03', '05'].includes(screen)) {
    const title = document.querySelector('main h1, header h1');
    if (title) title.textContent = screen === '03' ? 'Create project' : 'New test case';
    for (const field of main.querySelectorAll('input[type="text"], input[type="url"], header input[type="text"]')) {
      field.value = '';
    }
    document.querySelectorAll('header input[type="text"]').forEach(field => { field.value = ''; });
  }

  if (screen === '07' && params.get('state') === 'approved') {
    document.querySelectorAll('header a').forEach(link => {
      if (/Approve/.test(link.textContent)) link.hidden = true;
    });
    // The displayed payload is shared with the draft to illustrate the inspector.
    notice('Read-only approved-revision preview · v1.3 (b761d2e)');
    document.querySelectorAll('header span, header h1, main .rg-note:not(.rg-preview)').forEach(label => {
      if (!label.children.length) {
        label.textContent = label.textContent.replace(/v1\.4-draft(?:\s*\(c04f11a\))?/g, 'v1.3 (b761d2e)')
          .replace(/\bDRAFT\b/g, 'APPROVED').replaceAll('c04f11a', 'b761d2e');
      }
    });
    for (const paragraph of main.querySelectorAll('p')) {
      if (paragraph.textContent.includes('never automatically approved')) {
        paragraph.textContent = 'Approved baseline revisions are immutable.';
      }
    }
  }

  if (screen === '16') {
    const consent = main.querySelector('input[type="checkbox"]');
    const confirm = [...document.querySelectorAll('header a, header button')].find(
      action => /^(Confirm|Approve\b)/.test(action.textContent.trim()),
    );
    if (consent && confirm) {
      const button = document.createElement('button');
      button.type = 'button';
      button.className = confirm.className;
      button.textContent = confirm.textContent.trim();
      button.disabled = true;
      confirm.replaceWith(button);
      consent.addEventListener('change', () => { button.disabled = !consent.checked; });
      button.addEventListener('click', () => {
        const next = new URL(confirm.href);
        next.searchParams.set('state', 'approval-preview');
        location.href = next.href;
      });
    }
  }

  if (screen === '06') {
    const dialog = main.querySelector('dialog');
    const open = document.querySelector('[data-open-capture]');
    open?.addEventListener('click', () => {
      dialog.returnValue = '';
      dialog.showModal();
    });
    dialog?.addEventListener('close', () => {
      if (dialog.returnValue === 'capture') {
        location.href = dialog.querySelector('[data-review-url]').dataset.reviewUrl;
      }
    });
  }

  if (screen === '06' && params.get('state') === 'approval-preview') {
    notice('Approval preview complete. The sample baseline list is read-only.');
  }

  if (screen === '09') {
    const sha = main.querySelector('#commit-sha, label input[type="text"]');
    const start = [...document.querySelectorAll('header a')].find(link => /Start/i.test(link.textContent));
    if (sha && start) {
      sha.required = true;
      sha.pattern = '[0-9a-fA-F]{7,40}';
      const button = document.createElement('button');
      button.type = 'button';
      button.className = start.className;
      button.innerHTML = start.innerHTML;
      start.replaceWith(button);
      button.addEventListener('click', () => {
        if (sha.reportValidity()) location.href = start.href;
      });
    }
  }

  for (const button of document.querySelectorAll('header button')) {
    if (!button.hasAttribute('onclick') && /^Save\b/i.test(button.textContent.trim())) {
      button.addEventListener('click', () => {
        if ([...main.querySelectorAll('input, select, textarea')].every(field => field.reportValidity())) {
          notice('Save preview complete. Sample data is read-only.');
        }
      });
    }
  }

  for (const tablist of document.querySelectorAll('[role="tablist"]')) {
    const tabs = [...tablist.querySelectorAll('[role="tab"]')];
    function syncFocus() {
      tabs.forEach(tab => { tab.tabIndex = tab.getAttribute('aria-selected') === 'true' ? 0 : -1; });
    }
    syncFocus();
    tablist.addEventListener('click', syncFocus);
    tablist.addEventListener('keydown', event => {
      const current = tabs.indexOf(event.target);
      if (current < 0) return;
      const indices = {
        ArrowRight: (current + 1) % tabs.length,
        ArrowLeft: (current + tabs.length - 1) % tabs.length,
        Home: 0,
        End: tabs.length - 1,
      };
      if (!(event.key in indices)) return;
      event.preventDefault();
      const tab = tabs[indices[event.key]];
      tab.click();
      tab.focus();
    });
  }
})();
