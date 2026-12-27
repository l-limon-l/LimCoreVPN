/* SPDX-License-Identifier: GPL-2.0-only */
'use strict';
'require limcore.maintenance as maintenance';
'require limcore.about as about';

return maintenance.page(about.renderAbout);
