"""Local S3 protocol fixture. Verifies requests with botocore, never contacts AWS."""
from contextlib import contextmanager
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from unittest.mock import patch
from urllib.parse import urlsplit, parse_qs
import base64
import datetime
import hashlib
import hmac
import re
import secrets
import threading
import time


@contextmanager
def storage_fixture(tmp, mode):
    from botocore.awsrequest import AWSRequest
    from botocore.auth import S3SigV4QueryAuth
    from botocore.credentials import Credentials
    secret = secrets.token_hex(32)
    auth = Credentials('STAGECHECK', secret)
    objects = {}
    lock = threading.Lock()
    counts = {'GET':0,'PUT':0,'HEAD':0,'DELETE':0,'invalid':0,'damaged':0,'revoked':0}

    class Store(BaseHTTPRequestHandler):
        def log_message(self,*args): pass

        def reply(self,status,body=b''):
            self.send_response(status)
            self.send_header('Content-Length',str(len(body)))
            self.end_headers()
            if self.command!='HEAD':
                self.wfile.write(body)

        def handle_object(self):
            uri=urlsplit(self.path)
            probe='/assets/check-' in uri.path
            pattern=r'check-([0-9a-f]{64})\.bin' if probe else r'([0-9a-f]{64})\.wav'
            match=re.fullmatch(r'/(stage-bucket|public)/assets/'+pattern,uri.path)
            assert match and self.headers['Host']==host
            digest=match[2]
            if match[1]=='public':
                assert mode=='public' and self.command=='GET' and not uri.query
            else:
                items=parse_qs(uri.query)
                assert items['X-Amz-Expires']==['300']
                stamp=datetime.datetime.strptime(items['X-Amz-Date'][0],'%Y%m%dT%H%M%SZ')
                assert abs((datetime.datetime.now(datetime.timezone.utc).replace(tzinfo=None)-stamp).total_seconds())<70
                headers={}
                if self.command=='PUT':
                    assert self.headers.get('If-None-Match')=='*'
                    assert self.headers.get('Content-Type')=='application/octet-stream'
                    assert self.headers.get('x-amz-checksum-sha256')==base64.b64encode(bytes.fromhex(digest)).decode()
                    for name in ['Content-Length','If-None-Match','Content-Type','x-amz-checksum-sha256']:
                        headers[name]=self.headers[name]
                req=AWSRequest(method=self.command,url=origin+uri.path,headers=headers)
                with lock, patch('botocore.auth.get_current_datetime',return_value=stamp):
                    S3SigV4QueryAuth(auth,'s3','auto',expires=300).add_auth(req)
                assert hmac.compare_digest(req.url,origin+self.path)
            with lock:
                counts[self.command]+=1
            if self.command=='PUT':
                n=int(self.headers['Content-Length'])
                assert n==16 if probe else 16<n<=8*1024*1024
                data=self.rfile.read(n)
                assert len(data)==n and hashlib.sha256(data).hexdigest()==digest
                if digest in objects: return self.reply(412)
                objects[digest]=data
                return self.reply(200)
            if digest not in objects: return self.reply(404)
            if self.command=='DELETE':
                assert probe and len(objects.pop(digest))==16
                return self.reply(204)
            data=objects[digest]
            if self.command=='GET' and not probe:
                assert (tmp/'accept').is_file()
                if mode=='corrupt' and not counts['damaged']:
                    counts['damaged']+=1
                    data=data[:-1]+bytes([data[-1]^1])
                if mode=='revoke' and not (tmp/'cancelled').exists():
                    counts['revoked']+=1
                    (tmp/'in-flight').touch()
                    deadline=time.monotonic()+10
                    while time.monotonic()<deadline and not (tmp/'cancelled').is_file():
                        time.sleep(.05)
                    assert (tmp/'cancelled').is_file()
            self.reply(200,data)

        def do_GET(self):
            try: self.handle_object()
            except (BrokenPipeError,ConnectionResetError,ConnectionAbortedError): pass
            except Exception as error:
                counts['invalid']+=1
                print('Invalid local S3 request',self.command,type(error).__name__,flush=True)
                self.reply(400)
        do_PUT=do_HEAD=do_DELETE=do_GET

    server=ThreadingHTTPServer(('127.0.0.1',0),Store)
    host='127.0.0.1:'+str(server.server_port)
    origin='http://'+host
    files=[]
    worker=threading.Thread(target=server.serve_forever,daemon=True)
    worker.start()
    try:
        for role in 'ab':
            d=tmp/role/'config/miningqwq'
            d.mkdir(parents=True,exist_ok=True)
            path=d/'stagelink.properties'
            path.write_text(f'localStorageOrigin={origin}\n','utf8')
            files.append(path)
        path=tmp/'a/config/miningqwq/stagelink-server.properties'
        config=(f's3.endpoint={origin}\ns3.bucket=stage-bucket\ns3.accessKeyId=STAGECHECK\n'
                f's3.secretAccessKey={secret}\ns3.maxObjectMb=8\n')
        if mode=='public': config+=f's3.publicBaseUrl={origin}/public\n'
        if mode=='wizard':
            path.write_text('# 自定义设置不可丢失\nallowInBandAssetRelay=false\n','utf8')
            entry=tmp/'test-input'
            entry.write_text(origin+'\n'+secret+'\n','utf8')
            files.append(entry)
        else:
            path.write_text(config,'utf8')
        files.append(path)
        yield counts
        if mode=='wizard':
            result=path.read_text('utf8')
            assert '# 自定义设置不可丢失' in result and 'allowInBandAssetRelay=false' in result
            assert secret in result
    finally:
        server.shutdown()
        worker.join(4)
        server.server_close()
        for f in files: f.unlink(missing_ok=True)
    print('S3 QA',counts,flush=True)
    assert counts['invalid']==0 and len(objects)==2 and counts['HEAD']>=4 and counts['GET']>=3 and counts['PUT']==3 and counts['DELETE']==1
    if mode=='corrupt': assert counts['damaged']==1
    if mode=='revoke': assert counts['revoked']>=1 and counts['GET']>=3
