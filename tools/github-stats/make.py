#!/usr/bin/env python3
"""Draws the two cards of the owner's GitHub profile README, "GitHub Stats" and "Top Languages", in
the tokyonight look the profile used, and puts them on limcore.org/updates/github/ (stats.svg,
langs.svg). The public github-readme-stats deployment they came from was shut down; this reads the
same numbers through the GraphQL API with the local gh login, so private repositories count.

    python tools/github-stats/make.py [--no-upload]

Needs gh (logged in) and, for the upload, LIMCORE_SITE_UPLOAD_KEY. Run daily by the task
"LimCore GitHub stats" (register-task.ps1).
"""
import json
import os
import subprocess
import sys
import tempfile
from html import escape

USER = 'l-limon-l'
HERE = os.path.dirname(os.path.abspath(__file__))
UPLOAD = os.path.join(HERE, '..', 'site-upload.py')

# tokyonight, as github-readme-stats has it
BG, TITLE, TEXT, ICON = '#1a1b27', '#70a5fd', '#38bdae', '#bf91f3'
FAMILY = "'Segoe UI',Ubuntu,'Helvetica Neue',Sans-Serif"

QUERY = '''
query($login: String!, $after: String) {
  user(login: $login) {
    name
    contributionsCollection { totalCommitContributions restrictedContributionsCount }
    pullRequests { totalCount }
    issues { totalCount }
    repositoriesContributedTo(first: 1, contributionTypes: [COMMIT, ISSUE, PULL_REQUEST, REPOSITORY]) { totalCount }
    repositories(ownerAffiliations: OWNER, isFork: false, first: 100, after: $after) {
      pageInfo { hasNextPage endCursor }
      nodes {
        stargazerCount
        languages(first: 20, orderBy: {field: SIZE, direction: DESC}) { edges { size node { name color } } }
      }
    }
  }
}'''

# Lucide-like 16 px glyphs for the stat rows.
ICONS = {
    'star': 'M8 .25a.75.75 0 0 1 .67.42l1.88 3.81 4.2.61a.75.75 0 0 1 .42 1.28l-3.04 2.96.72 4.19a.75.75 0 0 1-1.09.79L8 12.33l-3.76 1.98a.75.75 0 0 1-1.09-.79l.72-4.19L.83 6.37a.75.75 0 0 1 .42-1.28l4.2-.61L7.33.67A.75.75 0 0 1 8 .25Z',
    'commit': 'M11.93 8.5a4 4 0 0 1-7.86 0H.75a.75.75 0 0 1 0-1.5h3.32a4 4 0 0 1 7.86 0h3.32a.75.75 0 0 1 0 1.5Zm-1.43-.75a2.5 2.5 0 1 0-5 0 2.5 2.5 0 0 0 5 0Z',
    'pr': 'M1.5 3.25a2.25 2.25 0 1 1 3 2.12v5.26a2.25 2.25 0 1 1-1.5 0V5.37A2.25 2.25 0 0 1 1.5 3.25Zm5.68-1.03L9.1.3a.25.25 0 0 1 .4.18V2h1a2.5 2.5 0 0 1 2.5 2.5v6.13a2.25 2.25 0 1 1-1.5 0V4.5a1 1 0 0 0-1-1h-1v1.52a.25.25 0 0 1-.4.18L7.18 3.28a.25.25 0 0 1 0-.36Z',
    'issue': 'M8 9.5a1.5 1.5 0 1 0 0-3 1.5 1.5 0 0 0 0 3ZM8 0a8 8 0 1 1 0 16A8 8 0 0 1 8 0ZM1.5 8a6.5 6.5 0 1 0 13 0 6.5 6.5 0 0 0-13 0Z',
    'repo': 'M2 2.5A2.5 2.5 0 0 1 4.5 0h8.75a.75.75 0 0 1 .75.75v12.5a.75.75 0 0 1-.75.75h-2.5a.75.75 0 0 1 0-1.5h1.75v-2h-8a1 1 0 0 0-.71 1.71.75.75 0 0 1-1.07 1.05A2.5 2.5 0 0 1 2 11.5Zm10.5-1h-8a1 1 0 0 0-1 1v6.71a2.5 2.5 0 0 1 1-.21h8Z',
}


def graphql():
    repos, after, user = [], None, None
    while True:
        args = ['gh', 'api', 'graphql', '-f', f'query={QUERY}', '-F', f'login={USER}']
        if after:
            args += ['-f', f'after={after}']
        data = json.loads(subprocess.run(args, check=True, capture_output=True, text=True, encoding='utf-8').stdout)
        user = data['data']['user']
        page = user['repositories']
        repos += page['nodes']
        if not page['pageInfo']['hasNextPage']:
            return user, repos
        after = page['pageInfo']['endCursor']


def number(n):
    return f'{n / 1000:.1f}k' if n >= 1000 else str(n)


def stats_card(user, repos):
    c = user['contributionsCollection']
    rows = [
        ('star', 'Total Stars Earned', sum(r['stargazerCount'] for r in repos)),
        ('commit', 'Total Commits (last year)', c['totalCommitContributions'] + c['restrictedContributionsCount']),
        ('pr', 'Total PRs', user['pullRequests']['totalCount']),
        ('issue', 'Total Issues', user['issues']['totalCount']),
        ('repo', 'Contributed to (last year)', user['repositoriesContributedTo']['totalCount']),
    ]
    width, height = 355, 195
    title = f"{escape(user['name'] or USER)}'s GitHub Stats"
    body = []
    for i, (icon, label, value) in enumerate(rows):
        y = 0 + i * 25
        body.append(
            f'<g transform="translate(25, {y})">'
            f'<svg x="0" y="-13" width="16" height="16" viewBox="0 0 16 16"><path fill="{ICON}" d="{ICONS[icon]}"/></svg>'
            f'<text x="25" y="0" class="stat">{label}:</text>'
            f'<text x="{width - 50}" y="0" class="stat bold" text-anchor="end">{number(value)}</text></g>')
    return f'''<svg xmlns="http://www.w3.org/2000/svg" width="{width}" height="{height}" viewBox="0 0 {width} {height}" fill="none" role="img" aria-label="{title}">
<style>.title{{font:600 18px {FAMILY};fill:{TITLE}}}.stat{{font:600 14px {FAMILY};fill:{TEXT}}}.bold{{font-weight:700}}</style>
<rect x="0.5" y="0.5" rx="4.5" width="{width - 1}" height="{height - 1}" fill="{BG}"/>
<text x="25" y="35" class="title">{title}</text>
<g transform="translate(0, 70)">{''.join(body)}</g>
</svg>
'''


def langs_card(repos, top=8):
    sizes, colors = {}, {}
    for r in repos:
        for e in r['languages']['edges']:
            name = e['node']['name']
            sizes[name] = sizes.get(name, 0) + e['size']
            colors[name] = e['node']['color'] or '#858585'
    total = sum(sizes.values()) or 1
    langs = sorted(sizes.items(), key=lambda kv: -kv[1])[:top]
    shown = sum(s for _, s in langs) or 1
    width = 355
    rows = (len(langs) + 1) // 2
    height = max(195, 90 + rows * 25)
    bar, x = [], 0.0
    for name, size in langs:
        w = (width - 50) * size / shown
        bar.append(f'<rect x="{x:.2f}" y="0" width="{w:.2f}" height="8" fill="{colors[name]}"/>')
        x += w
    legend = []
    for i, (name, size) in enumerate(langs):
        col, row = i % 2, i // 2
        legend.append(
            f'<g transform="translate({col * 155}, {row * 25})">'
            f'<circle cx="5" cy="6" r="5" fill="{colors[name]}"/>'
            f'<text x="15" y="10" class="lang">{escape(name)} {size * 100 / total:.2f}%</text></g>')
    return f'''<svg xmlns="http://www.w3.org/2000/svg" width="{width}" height="{height}" viewBox="0 0 {width} {height}" fill="none" role="img" aria-label="Most Used Languages">
<style>.title{{font:600 18px {FAMILY};fill:{TITLE}}}.lang{{font:400 11px {FAMILY};fill:{TEXT}}}</style>
<rect x="0.5" y="0.5" rx="4.5" width="{width - 1}" height="{height - 1}" fill="{BG}"/>
<text x="25" y="35" class="title">Most Used Languages</text>
<svg x="25" y="55" width="{width - 50}" height="8"><mask id="bar"><rect width="{width - 50}" height="8" rx="5" fill="#fff"/></mask><g mask="url(#bar)">{''.join(bar)}</g></svg>
<g transform="translate(25, 80)">{''.join(legend)}</g>
</svg>
'''


def main(argv):
    user, repos = graphql()
    with tempfile.TemporaryDirectory() as out:
        for name, svg in (('stats.svg', stats_card(user, repos)), ('langs.svg', langs_card(repos))):
            with open(os.path.join(out, name), 'w', encoding='utf-8', newline='\n') as f:
                f.write(svg)
        if '--no-upload' in argv:
            for name in ('stats.svg', 'langs.svg'):
                with open(os.path.join(HERE, name), 'w', encoding='utf-8', newline='\n') as f:
                    f.write(open(os.path.join(out, name), encoding='utf-8').read())
            print('written next to make.py')
            return
        subprocess.run([sys.executable, UPLOAD, 'sync', out, 'github', 'stats.svg', 'langs.svg'], check=True)


if __name__ == '__main__':
    main(sys.argv[1:])
