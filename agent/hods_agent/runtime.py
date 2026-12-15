"""Typed HODS execution service. No client-supplied shell commands are accepted."""
from __future__ import annotations
import difflib, hashlib, json, os, re, secrets, shutil, signal, sqlite3, stat, subprocess, tempfile, threading, time, uuid, xml.etree.ElementTree as ET
from concurrent.futures import ThreadPoolExecutor
from contextlib import contextmanager
from datetime import datetime, timezone
from pathlib import Path
from typing import Any
from fastapi import FastAPI, Header, HTTPException
from pydantic import BaseModel, ConfigDict, Field

VERSION = "1.0.0"
STATE = Path(os.environ.get("HODS_STATE_DIR", "/var/lib/hods-agent")).resolve()
ROOT = Path(os.environ.get("HODS_WORKSPACE_ROOT", "/var/lib/hods-agent/workspaces")).resolve()
TOKEN_FILE = Path(os.environ.get("HODS_TOKEN_FILE", "/var/lib/hods-agent/client.token"))
PAIR_FILE = Path(os.environ.get("HODS_PAIRING_CODE_FILE", "/var/lib/hods-agent/pairing.code"))
EXPIRY_FILE = TOKEN_FILE.with_suffix(".expires")
def stable_agent_id() -> str:
    configured = os.environ.get("HODS_AGENT_ID")
    if configured: return str(uuid.UUID(configured))
    STATE.mkdir(parents=True, exist_ok=True, mode=0o700)
    path = STATE / "agent.id"
    if path.exists(): return str(uuid.UUID(path.read_text().strip()))
    value = str(uuid.uuid4())
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    with os.fdopen(fd, "w") as stream: stream.write(value)
    return value
AGENT_ID = stable_agent_id()
PAIR_ATTEMPTS = 0
PAIR_LOCK = threading.Lock()
ACTIONS = {"WORKSPACE_INSPECT", "CODE_CHANGE", "BUILD", "TEST"}
MAX_OUTPUT = 256 * 1024
MAX_EDIT = 1024 * 1024
POOL = ThreadPoolExecutor(max_workers=2, thread_name_prefix="hods")
LOCK = threading.RLock()
PROCESSES: dict[str, subprocess.Popen] = {}
CANCEL_REQUESTED: set[str] = set()
STARTED = time.monotonic()
app = FastAPI(title="HODS Agent", version=VERSION)

def now() -> str:
    return datetime.now(timezone.utc).isoformat()

def db() -> sqlite3.Connection:
    STATE.mkdir(parents=True, exist_ok=True, mode=0o700)
    conn = sqlite3.connect(STATE / "agent.sqlite3", timeout=10)
    conn.row_factory = sqlite3.Row
    conn.execute("""CREATE TABLE IF NOT EXISTS executions(
      id TEXT PRIMARY KEY, digest TEXT NOT NULL, payload TEXT NOT NULL,
      state TEXT NOT NULL, result TEXT, updated TEXT NOT NULL)""")
    conn.commit()
    return conn

@contextmanager
def database():
    conn = db()
    try:
        yield conn
        conn.commit()
    except Exception:
        conn.rollback()
        raise
    finally:
        conn.close()

def audit(event: str, data: dict[str, Any]) -> None:
    STATE.mkdir(parents=True, exist_ok=True, mode=0o700)
    safe = {"at": now(), "event": event, "agent_id": AGENT_ID}
    for key in ("execution_id", "task_id", "project_id", "operation_id", "trace_id", "parent_operation_id", "conversation_id", "request_id", "action", "decision", "reason"):
        if key in data: safe[key] = str(data[key])[:160]
    policy = data.get("policy_snapshot")
    if isinstance(policy, dict) and policy.get("approval_id"):
        safe["approval_id"] = str(policy["approval_id"])[:64]
    fd = os.open(STATE / "audit.jsonl", os.O_WRONLY | os.O_CREAT | os.O_APPEND, 0o600)
    try:
        os.write(fd, (json.dumps(safe) + "\n").encode())
        os.fsync(fd)
    finally: os.close(fd)

def auth(value: str | None) -> None:
    expected = _token()
    supplied = value[7:].strip() if value and value.startswith("Bearer ") else ""
    if not expected or not secrets.compare_digest(expected, supplied):
        audit("authentication.denied", {"decision":"DENIED","reason":"invalid credential"})
        raise HTTPException(401, detail={"code":"UNAUTHORIZED","message":"Authentication failed"})

def _token() -> str:
    try:
        if int(EXPIRY_FILE.read_text().strip()) < int(time.time()): return ""
        return TOKEN_FILE.read_text().strip()
    except (OSError, ValueError):
        return ""

def valid_uuid(value: str) -> str:
    try: return str(uuid.UUID(value))
    except (ValueError, TypeError, AttributeError):
        raise HTTPException(422, detail={"code":"INVALID_ID","message":"UUID required"})

def workspace(ref: str) -> Path:
    if not re.fullmatch(r"[A-Za-z0-9._-]{1,128}", ref) or ref in {".",".."}:
        raise HTTPException(422, detail={"code":"INVALID_WORKSPACE","message":"Invalid workspace reference"})
    path = (ROOT / ref).resolve()
    if ROOT not in path.parents or not path.is_dir():
        raise HTTPException(404, detail={"code":"WORKSPACE_NOT_FOUND","message":"Workspace is not provisioned"})
    return path

def safe_file(root: Path, raw: str) -> Path:
    p = Path(raw)
    if not raw or not p.parts or p == Path(".") or p.is_absolute() or any(x in {"..",""} for x in p.parts):
        raise HTTPException(422, detail={"code":"INVALID_PATH","message":"Relative path required"})
    target = (root / p).resolve()
    if target != root and root not in target.parents:
        raise HTTPException(422, detail={"code":"PATH_ESCAPE","message":"Path escapes workspace"})
    cursor = root
    for part in p.parts[:-1]:
        cursor = cursor / part
        if cursor.is_symlink():
            raise HTTPException(422, detail={"code":"SYMLINK_PATH","message":"Symlink traversal forbidden"})
    return target

class Execution(BaseModel):
    model_config = ConfigDict(extra="forbid")
    schema_version: int = Field(1, ge=1, le=1)
    execution_id: str
    task_id: str
    project_id: str
    operation_id: str
    trace_id: str | None = None
    parent_operation_id: str | None = None
    conversation_id: str | None = None
    request_id: str | None = None
    agent_id: str
    action: str
    workspace_ref: str
    parameters: dict[str, Any] = Field(default_factory=dict)
    timeout_seconds: int = Field(900, ge=1, le=86400)
    policy_snapshot: dict[str, Any]

def validate(req: Execution) -> Path:
    for key in ("execution_id","task_id","project_id","operation_id","agent_id"):
        setattr(req, key, valid_uuid(getattr(req,key)))
    if req.parent_operation_id:
        req.parent_operation_id = valid_uuid(req.parent_operation_id)
    req.trace_id = (req.trace_id or req.operation_id).strip()
    if not req.trace_id or len(req.trace_id) > 128:
        raise HTTPException(422, detail={"code":"INVALID_TRACE_ID","message":"trace_id must contain 1..128 characters"})
    for key in ("conversation_id","request_id"):
        value = getattr(req,key)
        if value is not None and (not value.strip() or len(value) > 128):
            raise HTTPException(422, detail={"code":"INVALID_CONTEXT_FIELD","message":f"{key} must contain 1..128 characters"})
    if req.agent_id != AGENT_ID: raise HTTPException(409, detail={"code":"AGENT_MISMATCH","message":"Wrong agent"})
    if req.action not in ACTIONS: raise HTTPException(422, detail={"code":"ACTION_NOT_ALLOWED","message":"Unsupported typed action"})
    policy = req.policy_snapshot
    if not isinstance(policy.get("allowed_actions"), list) or req.action not in policy["allowed_actions"]:
        audit("authorization.denied", {**req.model_dump(),"decision":"DENIED","reason":"action absent from policy"})
        raise HTTPException(403, detail={"code":"POLICY_DENIED","message":"Action not allowed"})
    if not policy.get("policy_id") or not policy.get("policy_version"):
        raise HTTPException(422, detail={"code":"INVALID_POLICY","message":"Policy identity required"})
    if req.action == "CODE_CHANGE":
        try: valid_uuid(policy.get("approval_id"))
        except (HTTPException, TypeError):
            audit("authorization.denied", {**req.model_dump(),"decision":"DENIED","reason":"approval missing or invalid"})
            raise HTTPException(403, detail={"code":"APPROVAL_REQUIRED","message":"Code change requires a valid approval identifier"})
    return workspace(req.workspace_ref)

def persist(req: Execution, state: str, result: dict | None = None) -> None:
    payload = req.model_dump()
    digest = hashlib.sha256(json.dumps(payload, sort_keys=True).encode()).hexdigest()
    with database() as conn:
        old = conn.execute("SELECT digest FROM executions WHERE id=?", (req.execution_id,)).fetchone()
        if old and old["digest"] != digest:
            raise HTTPException(409, detail={"code":"IDEMPOTENCY_CONFLICT","message":"Execution ID payload mismatch"})
        conn.execute("""INSERT INTO executions VALUES(?,?,?,?,?,?)
          ON CONFLICT(id) DO UPDATE SET state=excluded.state,result=excluded.result,updated=excluded.updated""",
          (req.execution_id,digest,json.dumps(payload),state,json.dumps(result) if result else None,now()))

def run_profile(root: Path, action: str, timeout: int, execution_id: str) -> tuple[int,str,bool]:
    if not (root / "gradlew").is_file(): raise RuntimeError("Gradle wrapper missing")
    bwrap = shutil.which("bwrap")
    if not bwrap: raise RuntimeError("Build/test blocked: bubblewrap sandbox is unavailable")
    task = "assembleDebug" if action == "BUILD" else "testDebugUnitTest"
    argv = [bwrap, "--unshare-all", "--die-with-parent", "--new-session",
      "--ro-bind", "/", "/", "--tmpfs", "/tmp", "--dir", "/tmp/hods-workspace",
      "--dev", "/dev", "--proc", "/proc", "--tmpfs", "/etc/hods-agent",
      "--bind", str(root), "/tmp/hods-workspace", "--tmpfs", "/var/lib/hods-agent",
      "--chdir", "/tmp/hods-workspace", "--setenv", "PATH", "/usr/bin:/bin",
      "--setenv", "HOME", "/tmp/hods-workspace/.home",
      "--setenv", "GRADLE_USER_HOME", "/tmp/hods-workspace/.gradle-home",
      "--setenv", "LANG", "C.UTF-8", "./gradlew", "--no-daemon", "--offline", task]
    with tempfile.TemporaryFile() as output_file:
        proc = subprocess.Popen(argv,cwd=root,stdin=subprocess.DEVNULL,stdout=output_file,
          stderr=subprocess.STDOUT,shell=False,close_fds=True,start_new_session=True)
        with LOCK: PROCESSES[execution_id] = proc
        try:
            try:
                proc.wait(timeout=timeout)
                timed_out = False
            except subprocess.TimeoutExpired:
                os.killpg(proc.pid,signal.SIGKILL)
                proc.wait()
                timed_out = True
            output_file.seek(0, os.SEEK_END)
            size = output_file.tell()
            output_file.seek(max(0, size - MAX_OUTPUT))
            output = output_file.read(MAX_OUTPUT).decode("utf-8","replace")
            return (124 if timed_out else proc.returncode), output, timed_out
        finally:
            with LOCK: PROCESSES.pop(execution_id,None)

def execute(req: Execution, root: Path) -> None:
    started=now(); persist(req,"RUNNING"); audit("execution.started",req.model_dump())
    state,code,summary,metrics="FAILED",None,"",{}
    try:
        if req.action == "WORKSPACE_INSPECT":
            count=sum(1 for p in root.rglob("*") if p.is_file() and not p.is_symlink()
                      and not any(x in {".git",".gradle","build"} for x in p.relative_to(root).parts))
            state,summary,metrics="SUCCEEDED","Workspace inventory completed",{"file_count":count}
        elif req.action == "CODE_CHANGE":
            edits=req.parameters.get("edits")
            if not isinstance(edits,list) or not 1 <= len(edits) <= 100: raise ValueError("1..100 explicit edits required")
            total=0; changed=[]; prepared=[]
            for edit in edits:
                if not isinstance(edit,dict) or set(edit)!={"path","content"} or not isinstance(edit["content"],str):
                    raise ValueError("Each edit must contain only path and content")
                target=safe_file(root,edit["path"]); data=edit["content"].encode()
                total+=len(data)
                if total>MAX_EDIT: raise ValueError("Edit size limit exceeded")
                existed=target.is_file()
                previous=target.read_text(encoding="utf-8").splitlines(keepends=True) if existed else []
                replacement=edit["content"].splitlines(keepends=True)
                diff="".join(difflib.unified_diff(previous,replacement,fromfile=edit["path"],tofile=edit["path"],n=3))[:32768]
                prepared.append((target,data,edit["path"],"MODIFY" if existed else "ADD",diff))
            # Validate every path and payload before the first workspace write.
            for target,data,raw_path,change_type,diff in prepared:
                target.parent.mkdir(parents=True,exist_ok=True)
                temp=target.with_name(target.name+".hods-"+req.execution_id[:8])
                mode=stat.S_IMODE(target.stat().st_mode) if target.is_file() else 0o644
                fd=os.open(temp,os.O_WRONLY|os.O_CREAT|os.O_EXCL,0o600)
                os.fchmod(fd,mode)
                try:
                    with os.fdopen(fd,"wb") as stream: stream.write(data); stream.flush(); os.fsync(stream.fileno())
                    os.replace(temp,target)
                finally:
                    if temp.exists(): temp.unlink()
                changed.append({"path":raw_path,"change_type":change_type,
                  "sha256":hashlib.sha256(data).hexdigest(),"size_bytes":len(data),"diff":diff})
                metrics={"changed_files":len(changed),"files":changed}
            state,summary="SUCCEEDED","Approved file edits applied"
        else:
            code,output,timed_out=run_profile(root,req.action,req.timeout_seconds,req.execution_id)
            logs=STATE/"logs"; logs.mkdir(parents=True,exist_ok=True,mode=0o700)
            (logs/(req.execution_id+".log")).write_text(output,encoding="utf-8")
            with LOCK:
                cancelled = req.execution_id in CANCEL_REQUESTED
                CANCEL_REQUESTED.discard(req.execution_id)
            state = "CANCELLED" if cancelled else ("TIMED_OUT" if timed_out else ("SUCCEEDED" if code==0 else "FAILED"))
            summary=f"{req.action} exited {code}; output saved locally"
            metrics={"exit_code":code,"log_reference":req.execution_id+".log","output_bytes_captured":len(output.encode())}
            if req.action == "TEST":
                total=passed=failed=skipped=0
                report_dir=root/"app"/"build"/"test-results"/"testDebugUnitTest"
                if report_dir.is_dir():
                    for report in list(report_dir.glob("TEST-*.xml"))[:500]:
                        if report.stat().st_size > 5 * 1024 * 1024: continue
                        try:
                            suite=ET.parse(report).getroot()
                            tests=int(suite.attrib.get("tests",0))
                            failures=int(suite.attrib.get("failures",0))+int(suite.attrib.get("errors",0))
                            ignored=int(suite.attrib.get("skipped",0))
                            total+=tests; failed+=failures; skipped+=ignored
                            passed+=max(0,tests-failures-ignored)
                        except (ET.ParseError,ValueError,OSError): continue
                metrics.update({"total_tests":total,"passed_tests":passed,"failed_tests":failed,"skipped_tests":skipped})
    except Exception as exc:
        summary=f"Execution failed: {type(exc).__name__}: {str(exc)[:200]}"; state="FAILED"
    result={"execution_id":req.execution_id,"operation_id":req.operation_id,"trace_id":req.trace_id,
      "parent_operation_id":req.parent_operation_id,"conversation_id":req.conversation_id,"request_id":req.request_id,
      "final_state":state,
      "started_at":started,"finished_at":now(),"exit_code":code,"result_summary":summary[:2048],
      "metrics":metrics,"artifacts":[]}
    persist(req,state,result); audit("execution.finished",{**req.model_dump(),"decision":state,"reason":summary[:120]})

@app.get("/api/v1/health")
def health():
    return {"status":"READY" if _token() else "DEGRADED","api_version":"1","agent_version":VERSION,"uptime_seconds":int(time.monotonic()-STARTED)}

class PairRequest(BaseModel):
    pairing_code: str = Field(min_length=8, max_length=128)
    client_instance_id: str

@app.post("/api/v1/pair", status_code=201)
def pair(req: PairRequest):
    global PAIR_ATTEMPTS
    _ = valid_uuid(req.client_instance_id)
    with PAIR_LOCK:
        PAIR_ATTEMPTS += 1
        if PAIR_ATTEMPTS > 5:
            raise HTTPException(429, detail={"code":"PAIR_RATE_LIMIT","message":"Pairing temporarily locked"})
        try:
            expected = PAIR_FILE.read_text().strip()
            expired = time.time() - PAIR_FILE.stat().st_mtime > 600
        except OSError:
            expected = ""; expired = True
        if TOKEN_FILE.exists() or expired or not expected or not secrets.compare_digest(expected, req.pairing_code):
            audit("pairing.denied", {"decision":"DENIED","reason":"invalid or consumed pairing code"})
            raise HTTPException(409, detail={"code":"PAIRING_REJECTED","message":"Pairing code invalid, expired or already used"})
        fingerprint = os.environ.get("HODS_TLS_FINGERPRINT", "")
        if len(fingerprint) < 32:
            raise HTTPException(503, detail={"code":"TLS_NOT_CONFIGURED","message":"TLS fingerprint is not configured"})
        credential = secrets.token_urlsafe(48)
        expiry = int(time.time()) + 365 * 24 * 60 * 60
        TOKEN_FILE.parent.mkdir(parents=True, exist_ok=True, mode=0o700)
        fd = os.open(TOKEN_FILE, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
        with os.fdopen(fd, "w") as stream: stream.write(credential)
        EXPIRY_FILE.write_text(str(expiry))
        os.chmod(EXPIRY_FILE, 0o600)
        PAIR_FILE.unlink(missing_ok=True)
        audit("pairing.completed", {"decision":"ALLOWED","reason":"single-use pairing"})
        return {"agent_id":AGENT_ID,"credential":credential,
          "credential_expires_at":datetime.fromtimestamp(expiry,timezone.utc).isoformat(),
          "tls_fingerprint":fingerprint}

@app.get("/api/v1/agent")
def identity(authorization: str | None = Header(default=None)):
    auth(authorization)
    try: release = Path("/etc/astra_version").read_text().strip()
    except OSError:
        try:
            release = next((line.split("=",1)[1].strip().strip('"') for line in Path("/etc/os-release").read_text().splitlines() if line.startswith("PRETTY_NAME=")), "UNKNOWN")
        except OSError: release = "UNKNOWN"
    if "1.8.6" not in release:
        raise HTTPException(503, detail={"code":"UNSUPPORTED_OS","message":"Agent is not running on Astra Linux SE 1.8.6"})
    return {"agent_id":AGENT_ID,"runtime_id":os.uname().nodename,"platform":"ASTRA_LINUX",
      "os_release":"1.8.6","architecture":os.uname().machine,"capabilities":sorted(ACTIONS),
      "agent_version":VERSION,"tls_fingerprint":os.environ.get("HODS_TLS_FINGERPRINT","")}

@app.get("/api/v1/agent/status")
def agent_status(authorization: str | None = Header(default=None)):
    auth(authorization)
    with LOCK: active=list(PROCESSES)
    return {"agent_id":AGENT_ID,"status":"BUSY" if active else "IDLE","active_execution_ids":active,
      "last_heartbeat":now(),"heartbeat_interval_seconds":30}

@app.post("/api/v1/executions",status_code=202)
def submit(
    req: Execution,
    authorization: str | None = Header(default=None),
    idempotency_key: str = Header(alias="Idempotency-Key")
):
    auth(authorization)
    if idempotency_key != req.execution_id:
        raise HTTPException(400, detail={"code":"IDEMPOTENCY_KEY_MISMATCH","message":"Idempotency-Key must equal execution_id"})
    root=validate(req)
    digest=hashlib.sha256(json.dumps(req.model_dump(),sort_keys=True).encode()).hexdigest()
    with database() as conn: old=conn.execute("SELECT digest,state FROM executions WHERE id=?",(req.execution_id,)).fetchone()
    if old:
        if old["digest"]!=digest: raise HTTPException(409,detail={"code":"IDEMPOTENCY_CONFLICT","message":"Execution ID conflict"})
        return get_status(req.execution_id,authorization)
    persist(req,"QUEUED"); audit("execution.accepted",req.model_dump()); POOL.submit(execute,req,root)
    return {"execution_id":req.execution_id,"task_id":req.task_id,"operation_id":req.operation_id,
      "trace_id":req.trace_id,"agent_id":AGENT_ID,"state":"ACCEPTED","last_sequence_number":1,"updated_at":now()}

@app.get("/api/v1/executions/{execution_id}")
def get_status(execution_id: str, authorization: str | None = Header(default=None)):
    auth(authorization); eid=valid_uuid(execution_id)
    with database() as conn: row=conn.execute("SELECT payload,state,updated FROM executions WHERE id=?",(eid,)).fetchone()
    if not row: raise HTTPException(404,detail={"code":"NOT_FOUND","message":"Execution not found"})
    req=json.loads(row["payload"])
    return {"execution_id":eid,"task_id":req["task_id"],"operation_id":req["operation_id"],
      "trace_id":req["trace_id"],"agent_id":AGENT_ID,"state":row["state"],"last_sequence_number":1,"updated_at":row["updated"]}

@app.get("/api/v1/executions/{execution_id}/result")
def get_result(execution_id: str, authorization: str | None = Header(default=None)):
    auth(authorization); eid=valid_uuid(execution_id)
    with database() as conn: row=conn.execute("SELECT result FROM executions WHERE id=?",(eid,)).fetchone()
    if not row: raise HTTPException(404,detail={"code":"NOT_FOUND","message":"Execution not found"})
    if not row["result"]: raise HTTPException(409,detail={"code":"NOT_READY","message":"Execution is not finished"})
    return json.loads(row["result"])

@app.post("/api/v1/executions/{execution_id}/cancel",status_code=202)
def cancel(execution_id: str, authorization: str | None = Header(default=None)):
    auth(authorization); eid=valid_uuid(execution_id)
    with LOCK:
        proc=PROCESSES.get(eid)
        if proc: CANCEL_REQUESTED.add(eid)
    if not proc:
        raise HTTPException(409,detail={"code":"NOT_RUNNING","message":"Execution is not running"})
    os.killpg(proc.pid,signal.SIGTERM)
    audit("execution.cancel_requested",{"execution_id":eid,"decision":"CANCELLED"})
    return {"execution_id":eid,"state":"CANCELLED","updated_at":now()}

def main():
    import uvicorn
    uvicorn.run(app,host=os.environ.get("HODS_BIND","0.0.0.0"),port=int(os.environ.get("HODS_PORT","9443")),
      ssl_certfile=os.environ["HODS_TLS_CERT"],ssl_keyfile=os.environ["HODS_TLS_KEY"],log_level="info")

if __name__ == "__main__": main()
