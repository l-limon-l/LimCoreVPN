/* The core's features, or whatever STUB_FEATURES says; "none": no ubus. */
'use strict';

export function connect() {
	let features = getenv('STUB_FEATURES') ?? '{"with_quic":true,"with_utls":true}';
	return features == 'none' ? null : { call: () => json(features) };
};
