/* SPDX-License-Identifier: GPL-2.0-only */
'use strict';
'require baseclass';
'require dom';

// The keys are saved in UCI. Keep the two legacy sources available only on their existing rows.
const previous = {
	ai: _('ChatGPT and Claude (previous rule)'),
	google_ai: _('Google AI (previous rule)')
};

const groups = [
	[ _('AI groups'), { 'ai.all': _('All AI services') } ],
	[ _('AI assistants'), {
		'ai.chatgpt': 'ChatGPT · OpenAI, Codex, Sora', 'ai.claude': 'Claude · Anthropic, Claude Code',
		'ai.grok': 'Grok · xAI', 'ai.deepseek': 'DeepSeek', 'ai.perplexity': 'Perplexity',
		'ai.microsoft_copilot': 'Microsoft Copilot', 'ai.meta': 'Meta AI', 'ai.mistral': 'Mistral · Le Chat',
		'ai.manus': 'Manus', 'ai.monica': 'Monica', 'ai.dola': 'Dola · Cici', 'ai.camel': 'Camel AI'
	} ],
	[ _('Google AI services'), {
		'ai.gemini': 'Google Gemini', 'ai.aistudio': 'Google AI Studio', 'ai.notebooklm': 'NotebookLM',
		'ai.antigravity': 'Antigravity · Gemini Code Assist', 'ai.jules': 'Jules', 'ai.labs': 'Google Labs',
		'ai.flow': 'Google Flow', 'ai.opal': 'Opal', 'ai.stitch': 'Stitch', 'ai.deepmind': 'Google DeepMind'
	} ],
	[ _('AI coding and APIs'), {
		'ai.github_copilot': 'GitHub Copilot', 'ai.cursor': 'Cursor', 'ai.windsurf': 'Windsurf · Codeium',
		'ai.trae': 'Trae', 'ai.jetbrains': 'JetBrains AI', 'ai.opencode': 'OpenCode', 'ai.openrouter': 'OpenRouter',
		'ai.cerebras': 'Cerebras', 'ai.groq': 'Groq', 'ai.nvidia': 'NVIDIA API'
	} ],
	[ _('AI images and audio'), {
		'ai.firefly': 'Adobe Firefly', 'ai.designer': 'Microsoft Designer', 'ai.reve': 'Reve',
		'ai.elevenlabs': 'ElevenLabs', 'ai.hume': 'Hume AI'
	} ],
	[ _('Messaging and social networks'), {
		telegram: 'Telegram', discord: 'Discord', meta: 'Meta · Instagram, Facebook, WhatsApp',
		twitter: 'X · Twitter', tiktok: 'TikTok', google_meet: 'Google Meet'
	} ],
	[ _('Video, music and games'), {
		youtube: 'YouTube', spotify: 'Spotify', hdrezka: 'HDRezka', steam: _('Steam (without game downloads)'),
		epicgames: 'Epic Games', roblox: 'Roblox'
	} ],
	[ _('Apps and development'), {
		github: 'GitHub', google_play: 'Google Play', anydesk: 'AnyDesk'
	} ],
	[ _('Site categories'), {
		geoblock: 'GeoBlock', hodca: 'HODCA', news: _('International news sites'),
		anime: _('Anime streaming'), porn: _('Adult content')
	} ],
	[ _('Hosting and CDNs'), {
		aws: 'AWS · EC2, GameLift', cloudflare: 'Cloudflare', cloudfront: 'CloudFront',
		digitalocean: 'DigitalOcean', hetzner: 'Hetzner', ovh: 'OVH'
	} ],
	[ _('General lists'), {
		'russia-inside': 'Russia Inside · itdoginfo', refilter: 'Re:filter'
	} ]
];

const names = Object.assign({}, ...groups.map(([, services]) => services));

function updateAvailability(frame, selected) {
	const select = frame.querySelector('select');
	const taken = new Map();
	for (const { sid, source, number } of selected)
		if (sid !== frame.dataset.ruleSid && source && !taken.has(source))
			taken.set(source, number);
	for (const option of select.options) {
		const number = taken.get(option.value);
		const disabled = !!number && !option.selected;
		// Changing an attribute rebuilds the entire themed menu, including its search field.
		if (option.disabled === disabled && (!disabled || option.dataset.ruleNumber === String(number))) continue;
		option.disabled = disabled;
		if (disabled) {
			option.dataset.ruleNumber = number;
			option.title = _('Already in rule #%d').format(number);
			option.label = option.text + ' · ' + option.title;
		} else {
			delete option.dataset.ruleNumber;
			option.removeAttribute('title');
			option.removeAttribute('label');
		}
	}
}

function arrange(frame, sid, selectedSources) {
	const select = frame.querySelector('select');
	if (!select) return frame;
	const value = select.value;
	const opts = new Map(Array.from(select.options, o => [o.value, o]));
	for (const key of Object.keys(previous))
		if (key !== value) opts.get(key)?.remove();
	for (const [label, entries] of groups) {
		const group = E('optgroup', { label });
		for (const key of Object.keys(entries)) group.appendChild(opts.get(key));
		select.appendChild(group);
	}
	select.value = value;
	frame.dataset.ruleSid = sid;
	const refresh = () => updateAvailability(frame, selectedSources());
	refresh();
	frame.addEventListener('focusin', refresh);
	frame.addEventListener('pointerdown', ev => {
		if (!ev.target.closest('.outline-select-panel')) refresh();
	}, true);
	function refreshGrid() {
		const selected = selectedSources();
		const grid = frame.closest('.lc-rules');
		for (const field of grid?.querySelectorAll('.lc-sources') ?? [frame])
			updateAvailability(field, selected);
	}
	select.addEventListener('change', refreshGrid);
	// LuCI restores unsaved inline edits with setValue after closing a dialog.
	// This must update the other rows without marking them as changed.
	const widget = dom.findClassInstance(frame);
	const setValue = widget.setValue;
	widget.setValue = function(value) {
		setValue.call(this, value);
		refreshGrid();
	};

	// The theme uses clickable divs even for disabled options. Intercept its click and
	// arrow handlers before they can change selectedIndex, including in a closed menu.
	frame.addEventListener('click', ev => {
		const item = ev.target.closest('.outline-select-option');
		if (!item || !opts.get(item.dataset.value)?.disabled) return;
		ev.preventDefault();
		ev.stopImmediatePropagation();
	}, true);
	frame.addEventListener('keydown', ev => {
		if (ev.key !== 'ArrowDown' && ev.key !== 'ArrowUp') return;
		const wrapper = ev.target.closest('.outline-select');
		if (!wrapper || ev.target.matches('input')) return;
		ev.preventDefault();
		ev.stopImmediatePropagation();
		if (select.disabled) return;
		const step = ev.key === 'ArrowDown' ? 1 : -1;
		const rows = wrapper.querySelectorAll('.outline-select-option');
		for (let i = select.selectedIndex + step; i >= 0 && i < rows.length; i += step) {
			if (rows[i].hidden || select.options[i].disabled) continue;
			rows[i].click();
			break;
		}
	}, true);

	// The LimCore theme flattens optgroups into one panel. Keep its select, keyboard handling
	// and change events, adding headings and a local filter after it renders the options.
	frame.classList.add('lc-sources');
	let watchedPanel;
	new MutationObserver(() => {
		const panel = frame.querySelector('.outline-select-panel');
		if (!panel || panel.querySelector('.lc-source-search')) return;
		const items = [...panel.querySelectorAll('.outline-select-option')];
		if (!items.length) return;
		for (const item of items) {
			const option = opts.get(item.dataset.value);
			if (!option?.disabled) continue;
			item.setAttribute('aria-disabled', 'true');
			item.title = option.title;
			item.dataset.used = option.title;
		}
		const input = E('input', { type: 'search', 'class': 'lc-source-search', placeholder: _('Find a service'),
			'aria-label': _('Find a service'), autocomplete: 'off' });
		const empty = E('div', { 'class': 'lc-source-empty' }, _('No matching services'));
		// Scroll only the options. A sticky input left the rows behind its
		// margins clickable at the top of the popup.
		const list = E('div', { 'class': 'lc-source-list' }, [ ...items, empty ]);
		panel.replaceChildren(input, list);
		const sections = groups.map(([label, entries]) => {
			const rows = items.filter(item => Object.prototype.hasOwnProperty.call(entries, item.dataset.value));
			const title = E('div', { 'class': 'lc-source-heading' }, label);
			rows[0]?.before(title);
			return { rows, title };
		});
		function filter() {
			const query = input.value.toLocaleLowerCase().trim();
			for (const item of items)
				item.hidden = !!query && !item.textContent.toLocaleLowerCase().includes(query);
			for (const { rows, title } of sections) {
				if (query && title.textContent.toLocaleLowerCase().includes(query))
					for (const row of rows) row.hidden = false;
				title.hidden = rows.every(item => item.hidden);
			}
			empty.hidden = items.some(item => !item.hidden);
			list.scrollTop = 0;
		}
		input.addEventListener('input', filter);
		input.addEventListener('keydown', ev => {
			if (ev.key === 'Escape') return;
			ev.stopPropagation();
			if (ev.key === 'Enter') {
				ev.preventDefault();
				items.find(item => !item.hidden && item.dataset.value && !opts.get(item.dataset.value)?.disabled)?.click();
			}
		});
		if (watchedPanel !== panel) {
			watchedPanel = panel;
			panel.addEventListener('click', ev => ev.stopPropagation());
			const wrapper = panel.closest('.outline-select');
			new MutationObserver(() => {
				const search = panel.querySelector('.lc-source-search');
				if (search?.value && !wrapper.classList.contains('open')) {
					search.value = '';
					search.dispatchEvent(new Event('input'));
				}
			}).observe(wrapper, { attributes: true, attributeFilter: ['class'] });
		}
		filter();
	}).observe(frame, { childList: true, subtree: true });
	return frame;
}

return baseclass.extend({ names, previous, arrange });
