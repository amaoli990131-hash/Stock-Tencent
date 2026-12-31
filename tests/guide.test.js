'use strict';
const test = require('node:test');
const assert = require('node:assert/strict');
require('../app/src/main/assets/technical.js');
require('../app/src/main/assets/strategy.js');
require('../app/src/main/assets/guide.js');

const {Strategy, StrategyGuide: guide} = globalThis;
const catalogue = Strategy.groups.flatMap(group => group.items);
const fields = ['plain', 'rule', 'example', 'caution'];
const normalize = text => text.normalize('NFKC').replace(/\s+/g, '');
const numbers = text => new Set((normalize(text).match(/\d+(?:\.\d+)?/g) || []).map(Number));
const body = key => normalize(fields.map(field => guide[key][field]).join(' '));

test('策略说明书与策略库一一对应，98 项均可离线阅读', () => {
  const keys = catalogue.map(item => item.key);
  assert.equal(keys.length, 98);
  assert.deepEqual(Object.keys(guide).sort(), keys.sort());
  for (const {key, name} of catalogue) {
    const entry = guide[key];
    for (const field of fields) {
      const label = name + ' / ' + field;
      assert.equal(typeof entry[field], 'string', label);
      assert.match(entry[field], /[\u3400-\u9fff]/, label);
      assert.doesNotMatch(entry[field], /\$\{|\b(?:undefined|NaN|TODO)\b|\[object Object\]|待补充|待编写/, label);
    }
    assert.notEqual(normalize(entry.plain), normalize(entry.rule), name + ' 需另有白话解释');
    assert.notEqual(normalize(entry.example), normalize(entry.rule), name + ' 示例不能照抄规则');
  }
});

test('白话说明保留关键筛选门槛，核对策略引擎公开的数字', () => {
  // Use rule text only. Incidental numbers in examples cannot satisfy these checks.
  const thresholds = {
    big_cap:[10,15], pb_roe:[3,12,25], high_dividend:[3],
    food_beverage:[20,8], household_appliances:[10,20],
    buffet:[300,12,25], trinity:[20,10], davis:[20], derryman:[12,1.5],
    graham:[15,22.5], fisher:[15,30,10], golden_strategy:[50,70],
    over_drop_rebound:[20,15,3], kdj_super_golden:[20], rsi_golden:[6,12],
    rsi_oversold:[6,20], bias_golden:[6,12], one_rise_three_ma:[5,10,20]
  };
  for (const {key} of catalogue) {
    const ma = /^today_(?:up|dn)break_ma(\d+)$/.exec(key);
    const volume = /^today_volume_(?:expanding|shrinking)_([sml])$/.exec(key);
    const extreme = /^today_new(?:high|low)_in_(month|halfyear|year)$/.exec(key);
    if (ma) thresholds[key] = [+ma[1]];
    if (volume) thresholds[key] = [{s:5, m:20, l:60}[volume[1]]];
    if (extreme) thresholds[key] = [{month:20, halfyear:120, year:250}[extreme[1]]];
  }
  for (const [key, values] of Object.entries(thresholds)) {
    const actual = numbers(Strategy.describe(key));
    const stated = numbers(guide[key].rule);
    for (const value of values) {
      assert.ok(actual.has(value), key + ' 引擎门槛已经变更，请复核说明 ' + value);
      assert.ok(stated.has(value), key + ' 未在规则中写明 ' + value);
    }
  }
});

test('事件、资金和历史极值使用各自的时间窗口及数据来源', () => {
  for (const key of ['increase_holding','investor_investigation'])
    assert.match(body(key), /30|三十/, key);
  assert.match(body('major_force'), /100|百名|百只/);
  assert.match(body('institution_chasing'), /龙虎榜/);
  assert.match(body('abnormal_trade_at_dayend'), /14:30|14点半|14点30|两点半|2点半/);
  assert.match(body('margin_trade'), /1000万|1,000万|一千万|千万|10000000|0\.1亿/);
  for (const key of ['today_newhigh_in_hist','today_newlow_in_hist']) {
    assert.match(body(key), /名单|榜单|东方财富|东财|快照/, key);
  }
});
