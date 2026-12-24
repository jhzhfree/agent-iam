#!/usr/bin/env python3
"""Offline checks for the workforce realm template. Never print realm contents."""
import json
import sys


def validate(realm):
    errors = []
    if realm.get('realm') != 'workforce' or realm.get('enabled') is not True:
        errors.append('expected enabled workforce realm')
    if realm.get('registrationAllowed') is not False:
        errors.append('public self-registration must be off')
    if realm.get('bruteForceProtected') is not True:
        errors.append('enable brute force protection')
    for name, value in {'otpPolicyType': 'totp', 'otpPolicyAlgorithm': 'HmacSHA1',
                        'otpPolicyPeriod': 30, 'otpPolicyDigits': 6,
                        'otpPolicyLookAheadWindow': 1, 'otpPolicyCodeReusable': False}.items():
        if realm.get(name) != value:
            errors.append('unexpected or missing ' + name)

    def steps(alias, top):
        flows = [f for f in realm.get('authenticationFlows', []) if f.get('alias') == alias]
        if len(flows) != 1:
            return []
        flow = flows[0]
        if flow.get('providerId') != 'basic-flow' or flow.get('topLevel') is not top:
            return []
        ordered = sorted(flow.get('authenticationExecutions', []), key=lambda e: e['priority'])
        if len({e['priority'] for e in ordered}) != len(ordered):
            return []
        return [(e.get('flowAlias' if e['authenticatorFlow'] else 'authenticator'),
                 e['authenticatorFlow'], e['requirement']) for e in ordered]

    if realm.get('browserFlow') != 'workforce-browser' or steps('workforce-browser', True) != [
            ('auth-cookie', False, 'ALTERNATIVE'), ('workforce-factors', True, 'ALTERNATIVE')]:
        errors.append('unexpected workforce browser flow')
    if steps('workforce-factors', False) != [
            ('auth-username-password-form', False, 'REQUIRED'), ('auth-otp-form', False, 'REQUIRED')]:
        errors.append('expected mandatory password and OTP')
    clients = realm.get('clients', [])
    if not any(c.get('clientId') == 'agentiam-portal' and c.get('enabled') is True for c in clients):
        errors.append('missing enabled portal')
    for client in clients:
        if client.get('enabled') is False:
            continue
        if client.get('authenticationFlowBindingOverrides') or client.get('directAccessGrantsEnabled') is not False:
            errors.append('check client flow overrides and direct grants')
        if client.get('clientId') == 'agentiam-portal' and (
            client.get('standardFlowEnabled') is not True or client.get('implicitFlowEnabled') is not False
            or client.get('attributes', {}).get('pkce.code.challenge.method') != 'S256'):
            errors.append('check portal authorization code and S256 PKCE')
    return errors


if __name__ == '__main__':
    try:
        with open(sys.argv[1], encoding='utf-8') as source:
            failures = validate(json.load(source))
    except (OSError, ValueError, KeyError, IndexError, TypeError, AttributeError):
        sys.exit('Expected a valid workforce realm JSON file')
    if failures:
        sys.exit('\n'.join(failures))
    print('Workforce MFA template checks passed')
