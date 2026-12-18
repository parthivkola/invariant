#!/usr/bin/env python3
"""Exercise the hosted workspace boundary with disposable PostgreSQL and a local OIDC provider."""

import base64
import datetime
import hashlib
import http.cookiejar
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
import pathlib
import secrets
import socket
import subprocess
import tempfile
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from hosted_tenant_checks import check_tenant_execution

def local_port():
    with socket.socket() as sock:
        sock.bind(('127.0.0.1', 0))
        return sock.getsockname()[1]

def b64(data):
    return base64.urlsafe_b64encode(data).decode().rstrip('=')

def server_check():
    port = local_port()
    base = f'http://127.0.0.1:{port}'
    requests = {}
    class Provider(BaseHTTPRequestHandler):
        def log_message(self, *args):
            pass
        def send_json(self, data):
            self.send_response(200)
            self.send_header('Content-Type','application/json')
            self.end_headers()
            self.wfile.write(json.dumps(data).encode())
        def do_GET(self):
            if self.path == '/keys':
                self.send_json({'keys':[{'kty':'RSA','kid':'local-key','use':'sig','alg':'RS256','n':modulus,'e':'AQAB'}]})
            else:
                self.send_json({
                    'issuer':issuer, 'authorization_endpoint':issuer+'/authorize', 'token_endpoint':issuer+'/token',
                    'jwks_uri':issuer+'/keys', 'response_types_supported':['code'], 'subject_types_supported':['public'],
                    'id_token_signing_alg_values_supported':['RS256'], 'token_endpoint_auth_methods_supported':['client_secret_basic']
                })
        def do_POST(self):
            form = urllib.parse.parse_qs(self.rfile.read(int(self.headers['Content-Length'])).decode())
            subject, nonce, challenge, email_verified = requests.pop(form['code'][0])
            assert b64(hashlib.sha256(form['code_verifier'][0].encode()).digest()) == challenge
            now = int(time.time())
            claims = {'iss':issuer, 'aud':'test-client','sub':subject, 'iat':now,'exp':now+600,'nonce':nonce,
                      'email':subject+'@example.test','email_verified':email_verified}
            body = b64(json.dumps({'alg':'RS256','kid':'local-key'}).encode())+'.'+b64(json.dumps(claims).encode())
            signature = subprocess.check_output(['openssl','dgst','-sha256','-sign',str(key_file)],input=body.encode())
            self.send_json({'access_token':'stub-token','id_token':body+'.'+b64(signature),'token_type':'Bearer','expires_in':600})

    class NoRedirect(urllib.request.HTTPRedirectHandler):
        def redirect_request(self,*args,**kwargs):
            return None

    def api(browser, route, *, expect=200, method='GET', json_data=None, csrf=None, bearer=None,
            workspace_id=None, response_header=None, headers=None, raw=False):
        headers = dict(headers or {})
        if json_data is not None: headers['Content-Type'] = 'application/json'
        if csrf: headers['X-CSRF-Token'] = csrf
        if workspace_id: headers['X-Invariant-Workspace'] = workspace_id
        if bearer:
            headers['Authorization'] = 'Bearer ' + bearer
            headers['X-Forwarded-Proto'] = 'https'
        req = urllib.request.Request(base+route,data=json.dumps(json_data).encode() if json_data is not None else None,
                                     headers=headers,method=method)
        accepted = expect if isinstance(expect, tuple) else (expect,)
        try:
            with browser.open(req,timeout=10) as response:
                assert response.status in accepted,(route,response.status)
                if response_header:
                    return response.headers.get(response_header)
                if raw:
                    return response.read()
                return json.load(response) if expect != 204 else None
        except urllib.error.HTTPError as error:
            with error:
                assert error.code in accepted,(route,error.code,error.read())
                if 300 <= error.code < 400:
                    return error.headers.get('Location')
                return json.load(error)

    def oidc_callback(subject, *, signup=False, email_verified=True):
        browser = urllib.request.build_opener(NoRedirect(),urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar()))
        route = '/oauth2/signup/cognito' if signup else '/oauth2/authorization/cognito'
        auth_url = api(browser,route,expect=302)
        assert urllib.parse.urlsplit(auth_url).path == ('/signup' if signup else '/authorize')
        query = urllib.parse.parse_qs(urllib.parse.urlsplit(auth_url).query)
        assert query['code_challenge_method'] == ['S256']
        code = secrets.token_urlsafe(16)
        requests[code] = (subject,query['nonce'][0],query['code_challenge'][0],email_verified)
        callback = urllib.parse.urlsplit(query['redirect_uri'][0]).path
        location = api(browser,callback+'?'+urllib.parse.urlencode({'state':query['state'][0],'code':code}),expect=302)
        return browser, location

    def login(subject, *, signup=False):
        browser, location = oidc_callback(subject, signup=signup)
        assert location in ('/',base+'/')
        session = api(browser,'/api/v1/session')
        assert session['publicRegistration'] and not session['workspaces']
        csrf = session['csrfToken']
        assert csrf
        return browser, csrf

    with tempfile.TemporaryDirectory(prefix='invariant-oidc-check-') as temp:
        key_file = pathlib.Path(temp)/'provider.key'
        subprocess.run(['openssl','genpkey','-algorithm','RSA','-pkeyopt','rsa_keygen_bits:2048','-out',str(key_file)],
                       stderr=subprocess.DEVNULL,check=True)
        modulus_hex = subprocess.check_output(['openssl','rsa','-noout','-modulus','-in',str(key_file)],text=True).strip().split('=')[1]
        modulus = b64(bytes.fromhex(modulus_hex))
        provider = ThreadingHTTPServer(('127.0.0.1',0),Provider)
        issuer = 'http://127.0.0.1:'+str(provider.server_port)
        threading.Thread(target=provider.serve_forever,daemon=True).start()
        with socket.socket() as db_socket, socket.socket() as kafka_socket, socket.socket() as redis_socket:
            for listener in (db_socket, kafka_socket, redis_socket):
                listener.bind(('127.0.0.1',0))
            db_port, kafka_port, redis_port = (str(listener.getsockname()[1])
                                               for listener in (db_socket, kafka_socket, redis_socket))
        env = dict(os.environ,INVARIANT_PORT=str(port),INVARIANT_DB_PORT=db_port,
                   INVARIANT_DB_NAME='invariant',INVARIANT_DB_USER='invariant',INVARIANT_DB_PASSWORD=secrets.token_hex(18),
                   INVARIANT_KAFKA_PORT=kafka_port,INVARIANT_REDIS_PORT=redis_port,
                   INVARIANT_DISPATCH_ENABLED='true',INVARIANT_DISPATCH_BOOTSTRAP='127.0.0.1:'+kafka_port,
                   INVARIANT_EXECUTION_REDIS_ENABLED='true',INVARIANT_REDIS_URL='redis://127.0.0.1:'+redis_port,
                   INVARIANT_OIDC_ISSUER=issuer,INVARIANT_OIDC_CLIENT_ID='test-client',INVARIANT_OIDC_CLIENT_SECRET='local-test-secret',
                   INVARIANT_PUBLIC_REGISTRATION='true',INVARIANT_OIDC_LOGOUT_RETURN_URI=base)
        compose = ['docker','compose','-p','invariant-hosted-'+secrets.token_hex(5),'--profile','messaging']
        try:
            subprocess.run(compose+['up','-d','--wait','--wait-timeout','120'],env=env,check=True)
            db = subprocess.check_output(compose+['ps','-q','postgres'],env=env,text=True).strip()
            with tempfile.TemporaryFile(mode='w+') as log, subprocess.Popen(['java','-jar',
                'backend/target/invariant-backend-0.1.0-SNAPSHOT.jar','--spring.profiles.active=hosted',
                '--management.endpoint.health.show-components=always',
                '--invariant.retention.delay-ms=500',
                '--server.servlet.session.cookie.secure=false'],env=env,stdout=log,stderr=log) as spring:
                try:
                    for _ in range(160):
                        try:
                            with urllib.request.urlopen(base+'/actuator/health',timeout=.5) as res:
                                if json.load(res)['status']=='UP': break
                        except OSError:
                            if spring.poll() is not None: raise RuntimeError('Backend exited')
                            time.sleep(.2)
                    else: raise RuntimeError('Backend health timed out')
                    with urllib.request.urlopen(base+'/actuator/health/readiness',timeout=5) as res:
                        readiness = json.load(res)
                        assert readiness['status'] == readiness['components']['db']['status'] == 'UP'
                    pending, location = oidc_callback('pending', signup=True, email_verified=False)
                    assert location in ('/?verifyEmail=1',base+'/?verifyEmail=1')
                    session = api(pending,'/api/v1/session')
                    assert session['csrfToken'] is None and not session['workspaces']
                    api(pending,'/api/v1/projects',expect=401)
                    alice, at = login('alice', signup=True)
                    bob, bt = login('bob')
                    root = '/api/v1'
                    def write(client, token, path, value, status=200, method='POST'):
                        return api(client,root+path,method=method,json_data=value,csrf=token,expect=status)
                    workspace = write(alice,at,'/workspaces',{'name':'Alice workspace'})['id']
                    bob_workspace = write(bob,bt,'/workspaces',{'name':'Bob workspace'})['id']
                    assert not api(alice,root+'/projects')['items']
                    invite_path = f'/workspaces/{workspace}/invitations'
                    invite = write(alice,at,invite_path,{'email':'bob@example.test'},201)
                    write(bob,bt,'/workspaces/invitations/accept',{'token':invite['token']})
                    assert api(bob,root+'/session')['activeWorkspace'] == workspace
                    members = api(alice,root+f'/workspaces/{workspace}/members')
                    member = next(item['id'] for item in members if item['role']=='MEMBER')
                    write(alice,at,f'/workspaces/{workspace}/members/{member}',None,204,'DELETE')
                    api(bob,root+'/projects',workspace_id=workspace,expect=403)
                    write(bob,bt,'/workspaces/select',{'id':bob_workspace})
                    bob_project = write(bob,bt,'/projects',{'name':'Bob CI project'},201)['id']
                    project = write(alice,at,'/projects',{'name':'Alice private project'},201)['id']
                    env_id = write(alice,at,'/projects/'+project+'/environments',
                                   {'alias':'private','role':'CANDIDATE','allowedHosts':['localhost']},201)['id']
                    api(bob,root+'/projects/'+project,expect=404)
                    api(bob,root+'/environments/'+env_id,expect=404)
                    api(bob,root+'/projects/'+project+'/test-cases',expect=404)
                    write(bob,bt,'/projects/'+project+'/test-cases/imports/preview',{},404)
                    write(bob,bt,'/projects/'+project+'/agent-enrollments',{},404)
                    write(bob,bt,'/projects/'+project+'/ci-tokens',{},404)
                    assert [item['id'] for item in api(bob,root+'/projects')['items']] == [bob_project]
                    api(bob,root+'/projects',workspace_id=workspace,expect=403)
                    ci_token = write(bob,bt,'/projects/'+bob_project+'/ci-tokens', {
                        'name':'Bob CI','scopes':['runs:submit','runs:read','agents:bootstrap'],
                        'expiresAt':(datetime.datetime.now(datetime.UTC)+datetime.timedelta(hours=1)).isoformat()
                    },201)['credential']
                    stateless = urllib.request.build_opener(NoRedirect())
                    api(stateless,root+'/projects/'+project+'/run-evidence',method='POST',
                        json_data={},bearer=ci_token,expect=404)
                    api(bob,root+'/runs?projectId='+project,expect=404)
                    write(bob,bt,'/workspaces/select',{'id':workspace},403)
                    check_tenant_execution(api, db, stateless, (alice, at, project, env_id),
                                           (bob, bt, bob_project), ci_token)
                    invite = write(alice,at,f'/workspaces/{workspace}/invitations',{'email':'bob@example.test'},201)
                    wrong = write(alice,at,f'/workspaces/{workspace}/invitations',{'email':'other@example.test'},201)
                    write(bob,bt,'/workspaces/invitations/accept',{'token':wrong['token']},404)
                    expired = write(alice,at,f'/workspaces/{workspace}/invitations',{'email':'bob@example.test'},201)
                    # Move only this test invite across its cutoff so the smoke can exercise real expiry.
                    aged = subprocess.check_output(
                        ['docker','exec','-i',db,'psql','-XqtA','-v','ON_ERROR_STOP=1',
                         '-v',f"invite_id={expired['id']}",'-U','invariant','-d','invariant'],
                        input="UPDATE invariant.workspace_invitations SET expires_at=clock_timestamp()-interval '1 second' "
                              "WHERE id=:'invite_id' RETURNING id;\n",text=True)
                    assert aged.strip() == expired['id']
                    write(bob,bt,'/workspaces/invitations/accept',{'token':expired['token']},404)
                    assert api(bob,root+'/session')['activeWorkspace'] == bob_workspace
                    write(bob,bt,'/workspaces/select',{'id':workspace},403)
                    revoked = write(alice,at,f'/workspaces/{workspace}/invitations',{'email':'bob@example.test'},201)
                    write(alice,at,f"/workspaces/{workspace}/invitations/{revoked['id']}",None,204,'DELETE')
                    write(bob,bt,'/workspaces/invitations/accept',{'token':revoked['token']},404)
                    write(bob,bt,'/workspaces/invitations/accept',{'token':invite['token']})
                    api(bob,root+'/projects/'+project)
                    api(bob,root+f'/workspaces/{workspace}/members',expect=403)
                    api(bob,root+f'/projects/{project}/ci-tokens',expect=403)
                    api(bob,root+f'/projects/{project}/llm-settings',expect=403)
                    write(bob,bt,f'/projects/{project}/agent-enrollments',{},403)
                    # Bob's other tab still displays his own workspace after the invitation changes the session default.
                    assert [item['id'] for item in api(bob,root+'/projects',workspace_id=bob_workspace)['items']] == [bob_project]
                    tab_project = api(bob,root+'/projects',workspace_id=bob_workspace,csrf=bt,method='POST',
                                      json_data={'name':'Bob tab project'},expect=201)['id']
                    api(bob,root+'/projects/'+tab_project,expect=404)
                    api(bob,root+'/projects/'+tab_project,workspace_id=bob_workspace)
                    write(bob,bt,'/projects',{'name':'Unauthorized'},403)
                    write(bob,bt,'/workspaces/invitations/accept',{'token':invite['token']},404)
                    members = api(alice,root+f'/workspaces/{workspace}/members')
                    member = next(member['id'] for member in members if member['role']=='MEMBER')
                    write(alice,at,f'/workspaces/{workspace}/members/{member}',None,204,'DELETE')
                    api(bob,root+'/projects/'+project,expect=403)
                    api(bob,root+'/projects',workspace_id=workspace,expect=403)
                    for number in range(9):
                        write(alice,at,'/projects',{'name':f'Quota project {number}'},201)
                    write(alice,at,'/projects',{'name':'Above quota'},409)
                    logout = api(alice,root+'/session/logout',expect=204,method='POST',csrf=at,
                                 response_header='X-Invariant-Logout-Url')
                    parsed = urllib.parse.urlsplit(logout)
                    assert parsed.path == '/logout'
                    assert urllib.parse.parse_qs(parsed.query) == {'client_id':['test-client'], 'logout_uri':[base]}
                    api(alice,root+'/projects',expect=401)
                    print('Hosted readiness, PKCE, unverified-email denial, invitation expiry, workspace isolation, '
                          'two-tab scoping, role checks and revocation passed.')
                except Exception:
                    log.seek(0)
                    print(log.read()[-5500:])
                    raise
                finally:
                    spring.terminate()
        finally:
            subprocess.run(compose+['down','--volumes'],env=env,check=True)
            provider.shutdown()

if __name__ == '__main__':
    server_check()
