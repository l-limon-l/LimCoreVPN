/* SPDX-License-Identifier: GPL-2.0-or-later */
/* The production link parser (links_parse.uc) as the node page's RPC answers it.
 * Needs the ucode interpreter; UCODE names another one. */
'use strict';
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { execFileSync } = require('node:child_process');
const scripts = path.resolve(__dirname, '../root/etc/limcore/scripts');
module.exports = function linksParse(lines, features) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'limcore-links-'));
  try {
    const file = path.join(dir, 'request');
    fs.writeFileSync(file, JSON.stringify({ lines, features }));
    const out = execFileSync(process.env.UCODE || 'ucode', ['-L', scripts, path.join(scripts, 'links_parse.uc'), file]);
    if (fs.existsSync(file)) throw new Error('the request with secrets was left behind');
    return JSON.parse(out);
  } finally { fs.rmSync(dir, { recursive: true }); }
};
