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
    if (screen === '05') main.querySelector('#fixture-history').hidden = true;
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

  for (const form of main.querySelectorAll('[data-review-decision]')) {
    const { decision, rationale } = form.elements;
    const result = form.querySelector('[data-review-result]');
    const next = form.querySelector('[data-review-next]');
    form.addEventListener('input', () => {
      rationale.setCustomValidity('');
      result.textContent = '';
      next.hidden = true;
    });
    form.addEventListener('submit', event => {
      event.preventDefault();
      rationale.setCustomValidity(rationale.value.trim() ? '' : 'Enter a rationale.');
      if (!rationale.reportValidity()) return;
      const { next: path, label, result: message } = decision.selectedOptions[0].dataset;
      result.textContent = 'Decision preview. ' + message;
      next.href = path;
      next.textContent = label;
      next.hidden = false;
    });
  }

  const retire = main.querySelector('[data-retire-fixture]');
  if (retire) {
    const dialog = retire.closest('section').querySelector('dialog');
    retire.addEventListener('click', () => {
      dialog.returnValue = '';
      dialog.showModal();
    });
    dialog.addEventListener('close', () => {
      if (dialog.returnValue === 'retire') {
        main.querySelector('[data-retirement-result]').textContent =
          'Retirement preview complete. Future captures would exclude this fixture.';
      }
    });
  }

  if (screen === '03' && params.get('mode') === 'new') {
    main.querySelectorAll('[data-new-clear]').forEach(field => { field.value = ''; });
    main.querySelectorAll('#routing select').forEach(field => { field.selectedIndex = 0; });
  }

  if (screen === '12') {
    const agents = main.querySelector('#agents');
    const roster = agents.querySelector('[data-roster]');
    const dialog = agents.querySelector('dialog');
    const enrollment = dialog.querySelector('[data-enrollment]');
    const name = enrollment.querySelector('input');
    const status = agents.querySelector('[data-agent-status]');
    let selected;

    function showAgentDialog(row) {
      selected = row;
      dialog.returnValue = '';
      dialog.querySelector('form').reset();
      name.setCustomValidity('');
      name.disabled = enrollment.hidden = Boolean(row);
      const action = row ? 'Revoke' : 'Enroll';
      dialog.querySelector('h2').textContent = action + ' agent';
      dialog.querySelector('[data-confirm]').textContent = action;
      dialog.querySelector('[data-instructions]').textContent = row
        ? 'Revoke ' + row.querySelector('strong').textContent + '? It will lose access to Commerce API tasks.'
        : 'Install the agent in your test network. Store its project token locally and start it to report its first heartbeat.';
      dialog.showModal();
    }

    agents.querySelector('[data-enroll]').onclick = () => showAgentDialog(null);
    roster.addEventListener('click', event => {
      const button = event.target.closest('[data-revoke]');
      if (button) showAgentDialog(button.closest('.rg-agent'));
    });
    dialog.querySelector('[data-cancel]').onclick = () => dialog.close('cancel');
    name.oninput = () => name.setCustomValidity('');
    dialog.querySelector('form').onsubmit = event => {
      if (!selected && [...roster.querySelectorAll('strong')].some(item => item.textContent === name.value)) {
        event.preventDefault();
        name.setCustomValidity('Choose a unique agent name.');
        name.reportValidity();
      }
    };
    dialog.onclose = () => {
      if (dialog.returnValue !== 'confirm') return;
      if (selected) {
        status.textContent = selected.querySelector('strong').textContent + ' revoked in this preview.';
        selected.remove();
      } else {
        const row = document.createElement('div');
        row.className = 'rg-agent';
        row.innerHTML = '<div><strong></strong><br></div><button class="rg-link" data-revoke>Revoke</button>';
        row.querySelector('strong').textContent = name.value;
        row.querySelector('div').append(enrollment.querySelector('select').value + ' · Awaiting first heartbeat');
        roster.append(row);
        status.textContent = 'Enrollment preview only. No live token was issued.';
      }
    };

    const gate = main.querySelector('[data-gate]');
    for (const button of main.querySelectorAll('button')) {
      if (/Copy( gate steps)?$/.test(button.textContent.trim())) {
        button.onclick = async () => {
          try {
            await navigator.clipboard.writeText([...gate.children].map(item => item.textContent).join('\n'));
            button.textContent = 'Copied';
          } catch {
            const range = document.createRange();
            range.selectNodeContents(gate);
            getSelection().removeAllRanges();
            getSelection().addRange(range);
            button.textContent = 'Steps selected';
          }
        };
      }
    }
  }

  if (screen === '16') {
    const consent = main.querySelector('input[type="checkbox"]');
    const rationale = main.querySelector('[data-approval-rationale]');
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
      const updateConfirm = () => {
        button.disabled = !consent.checked || !rationale?.value.trim();
      };
      consent.addEventListener('change', updateConfirm);
      rationale?.addEventListener('input', updateConfirm);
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

  if (screen === '13' && /^[0-9a-f]{7,40}$/i.test(params.get('sha') || '')) {
    main.querySelector('[data-sha]').textContent = params.get('sha');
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
        if (!sha.reportValidity()) return;
        const live = new URL(start.href);
        live.searchParams.set('sha', sha.value);
        location.href = live.href;
      });
      sha.addEventListener('input', () => {
        const summary = main.querySelector('[data-sha]');
        if (summary) summary.textContent = sha.value || '—';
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

const evidenceTrigger = document.querySelector('[data-evidence-open]');
if (evidenceTrigger) {
  const drawer = document.querySelector('.rg-evidence');
  evidenceTrigger.addEventListener('click', () => drawer.showModal());
  drawer.addEventListener('close', () => evidenceTrigger.focus());
}
