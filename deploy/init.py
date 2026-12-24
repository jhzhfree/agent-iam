#!/usr/bin/env python3
"""Generate local lab credentials and realm imports. Never overwrite existing installation."""
import json, os, pathlib, secrets, re
source=os.environ.get("DIRECTORY_SYNC_SOURCE","")
if source and not re.fullmatch("[a-z][a-z0-9_-]{0,31}",source): raise SystemExit("Invalid directory source")
root=pathlib.Path(__file__).resolve().parent.parent
out=root/'deploy'/'generated'
os.umask(0o077)
if (root/'.env').exists() or out.exists(): raise SystemExit('Already initialized; do not overwrite secrets.')
out.mkdir(mode=0o700)
s=lambda: secrets.token_urlsafe(36)
values={k:s() for k in ['POSTGRES_PASSWORD','KC_DB_PASSWORD','DATABASE_PASSWORD','PROVISION_SECRET','API_KEY_PEPPER','KC_BOOTSTRAP_ADMIN_PASSWORD','CONSOLE_PASSWORD']}
values['KC_BOOTSTRAP_ADMIN_USERNAME']='bootstrap-admin'
values['KEYCLOAK_VERSION']='26.8.2'
if source: values["IAM_SYNC_SECRET"]=s()
(root/'.env').write_text('\n'.join(f'{k}={v}' for k,v in values.items())+'\n')
base={'enabled':True,'sslRequired':'none','internationalizationEnabled':True,'supportedLocales':['en','zh-CN'],'defaultLocale':'en','registrationAllowed':False,'accessTokenLifespan':300,'bruteForceProtected':True}
agent={**base,'realm':'agents','attributes':{'allowedProtocolMapperTypesForClientAdministrators':'oidc-audience-mapper'},'clients':[{'clientId':'agentiam-provisioner','defaultClientScopes':['basic','roles'],'optionalClientScopes':['kc-admin-api'],'enabled':True,'protocol':'openid-connect','publicClient':False,'secret':values['PROVISION_SECRET'],'serviceAccountsEnabled':True,'standardFlowEnabled':False,'directAccessGrantsEnabled':False,'implicitFlowEnabled':False,'fullScopeAllowed':True}], 'users':[{'username':'service-account-agentiam-provisioner','enabled':True,'serviceAccountClientId':'agentiam-provisioner','clientRoles':{'realm-management':['manage-clients','view-users','query-users','view-clients']}}]}
admin={**base,'realm':'management','roles':{'realm':[{'name':'platform-admin'}]},'clients':[{'clientId':'agentiam-console','enabled':True,'protocol':'openid-connect','publicClient':True,'standardFlowEnabled':True,'directAccessGrantsEnabled':False,'implicitFlowEnabled':False,'redirectUris':['http://localhost:5173/*'],'webOrigins':['http://localhost:5173'],'attributes':{'pkce.code.challenge.method':'S256'},'protocolMappers':[{'name':'control-audience','protocol':'openid-connect','protocolMapper':'oidc-audience-mapper','config':{'included.custom.audience':'agentiam-control','access.token.claim':'true','id.token.claim':'false'}}]}], 'users':[{'username':'operator','requiredActions':['UPDATE_PASSWORD'],'email':'operator@example.invalid','firstName':'Lab','lastName':'Operator','enabled':True,'credentials':[{'type':'password','value':values['CONSOLE_PASSWORD'],'temporary':True}],'realmRoles':['platform-admin']}]}
portal={**admin['clients'][0], 'clientId':'agentiam-portal','fullScopeAllowed':False,
        'redirectUris':['http://localhost:5173/me','http://localhost:5173/me/*'],
        'attributes':{'pkce.code.challenge.method':'S256','post.logout.redirect.uris':'http://localhost:5173/me'},
        'protocolMappers':[{'name':'employee-audience','protocol':'openid-connect',
            'protocolMapper':'oidc-audience-mapper','config':{'included.custom.audience':'agentiam-self',
            'access.token.claim':'true','id.token.claim':'false'}}]}
workforce={**base,'realm':'workforce','clients':[portal],'users':[],'eventsEnabled':True,
           'adminEventsEnabled':True,'eventsExpiration':604800}
# Each human realm owns its browser flow. Workload clients do not use it.
for realm in (workforce, admin):
    prefix=realm['realm']
    realm.update(
        otpPolicyType='totp', otpPolicyAlgorithm='HmacSHA1', otpPolicyDigits=6,
        otpPolicyPeriod=30, otpPolicyLookAheadWindow=1, otpPolicyCodeReusable=False,
        browserFlow=prefix+'-browser',
        authenticationFlows=[
            {'alias':prefix+'-browser','providerId':'basic-flow','topLevel':True,'builtIn':False,
             'authenticationExecutions':[
                 {'authenticator':'auth-cookie','authenticatorFlow':False,'requirement':'ALTERNATIVE','priority':10},
                 {'flowAlias':prefix+'-factors','authenticatorFlow':True,'requirement':'ALTERNATIVE','priority':20}]},
            {'alias':prefix+'-factors','providerId':'basic-flow','topLevel':False,'builtIn':False,
             'authenticationExecutions':[
                 {'authenticator':'auth-username-password-form','authenticatorFlow':False,'requirement':'REQUIRED','priority':10},
                 {'authenticator':'auth-otp-form','authenticatorFlow':False,'requirement':'REQUIRED','priority':20}]}
        ])
admin.update(rememberMe=False, ssoSessionIdleTimeout=900, ssoSessionMaxLifespan=28800,
             eventsEnabled=True, adminEventsEnabled=True, eventsExpiration=604800)
(out/'workforce-realm.json').write_text(json.dumps(workforce,indent=2))
(out/'agents-realm.json').write_text(json.dumps(agent,indent=2))
if source:
    client='agentiam-sync-'+source
    admin['clients'].append({
        'clientId':client, 'enabled':True, 'protocol':'openid-connect',
        'publicClient':False, 'serviceAccountsEnabled':True, 'standardFlowEnabled':False,
        'directAccessGrantsEnabled':False, 'implicitFlowEnabled':False, 'fullScopeAllowed':False,
        'secret':values['IAM_SYNC_SECRET'], 'defaultClientScopes':['basic'],
        'protocolMappers':[
            {'name':'directory-audience','protocol':'openid-connect','protocolMapper':'oidc-audience-mapper',
             'config':{'included.custom.audience':'agentiam-sync','access.token.claim':'true','id.token.claim':'false'}},
            {'name':'directory-source','protocol':'openid-connect','protocolMapper':'oidc-hardcoded-claim-mapper',
             'config':{'claim.name':'directory_source','claim.value':source,'jsonType.label':'String',
                       'access.token.claim':'true','id.token.claim':'false'}}]})
    admin['users'].append({'username':'service-account-'+client,'enabled':True,'serviceAccountClientId':client})
(out/'management-realm.json').write_text(json.dumps(admin,indent=2))
# Keycloak container runs non-root; copy to its private image/build context via init entrypoint volume permissions.
for p in out.glob('*.json'): p.chmod(0o644)
# directory traversal needed by container UID; host file secrets still protected by parent project's access controls.
out.chmod(0o700)
print('Initialized local lab. Console username: operator. Password: CONSOLE_PASSWORD in .env. Keep .env and deploy/generated private. Never commit them.')
