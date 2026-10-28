/* SPDX-License-Identifier: GPL-2.0-only */
'use strict';
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');

// LuCI requires a Class subclass and instantiates it. Returning the factory's raw
// object, as the old test fixture did, skips that contract and hides broken views.
let Class;
if (process.env.LIMCORE_LUCI_SOURCE) {
  const source = fs.readFileSync(process.env.LIMCORE_LUCI_SOURCE, 'utf8');
  const start = source.indexOf('const toCamelCase=');
  const end = source.indexOf('const Headers=Class.extend');
  assert.ok(start >= 0 && end > start, 'actual LuCI Class implementation located');
  Class = vm.runInNewContext(source.slice(start, end) + '\nClass;', {
    LuCI: { prototype: { isArguments: value => Object.prototype.toString.call(value) === '[object Arguments]' } }
  });
} else {
  Class = class {};
  Class.extend = function(properties) {
    const Parent = this;
    class Child extends Parent {}
    Object.assign(Child.prototype, properties);
    return Child;
  };
  Class.isSubclass = value => typeof value === 'function' && value.prototype instanceof Class;
}
const baseclass = Class.extend({});
function loadModule(filename, dependencies = {}) {
  const source = fs.readFileSync(filename, 'utf8');
  const names = ['baseclass', ...Object.keys(dependencies)];
  const factory = new Function(...names, source);
  const constructor = factory(baseclass, ...Object.values(dependencies));
  assert.ok(Class.isSubclass(constructor), filename + ': LuCI factory must yield a valid constructor');
  return new constructor();
}
module.exports = { loadModule };
