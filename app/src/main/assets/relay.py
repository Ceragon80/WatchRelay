"""Small fixed-operation adapter for an existing Termux installation."""
import datetime as dt
import fcntl
import json
from pathlib import Path
import subprocess
import sys
import time

HOME = Path.home()
BASE = HOME / "HealthMonitor"
OUT = BASE / "export33"
APP = HOME / "HealthExport33.py"
INDEX = OUT / "GB_Health_Index.txt"
TZ = dt.timezone(dt.timedelta(hours=3))


def running():
    if not (OUT / "worker.lock").exists():
        return False
    with (OUT / "worker.lock").open("a") as f:
        try:
            fcntl.flock(f, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            return True
    return False


def choose(index, now, first, minutes):
    order = [first, "Fit5" if first == "W4" else "W4"]
    latest = {}
    for day in index.get("days", {}).values():
        for device in order:
            stats = day.get(device, {}).get("stats", {})
            for table, field, key in [
                ("HUAWEI_ACTIVITY_SAMPLE", "HEART_RATE", "hr"),
                ("HUAWEI_ACTIVITY_SAMPLE", "STEPS", "steps"),
                ("BATTERY_LEVEL", "LEVEL", "battery"),
            ]:
                a = stats.get(table, {}).get(field)
                if not a:
                    continue
                t = int(dt.datetime.fromisoformat(a[5]).timestamp())
                if 0 < t <= now and t > latest.get((device,key), (0,))[0]:
                    latest[device,key] = (t,a[4])
    result = {}
    for dev in order:
        h = latest.get((dev,"hr"),(0,None))
        s = latest.get((dev,"steps"),(0,None))
        result[dev] = dict(last=max(h[0],s[0]),hr=h[1],when=h[0],
                           battery=latest.get((dev,"battery"),(0,None))[1],
                           batteryTime=latest.get((dev,"battery"),(0,None))[0])
    result["selected"] = next((d for d in order if result[d]["when"] and
                                now-result[d]["when"] <= minutes*60), "")
    return result


def main(args):
    op, first, limit = args
    if first not in ("W4","Fit5") or limit not in ("5","10","15","30","60"):
        raise ValueError()
    if not APP.is_file():
        return {"error":"Нет ~/HealthExport33.py в Termux"}
    if op in ("install","stop","once"):
        p = subprocess.run([sys.executable,str(APP),op],cwd=HOME,capture_output=True,
                           timeout=720,stdin=subprocess.DEVNULL)
        if p.returncode:
            return {"error":"Ошибка HealthExport33. Проверьте status в Termux."}
        if op == "once" and b"SYNC OK" not in p.stdout:
            return {"error":"Идёт другая выгрузка. Обновите статус позже."}
    elif op != "status":
        raise ValueError()
    data = {"enabled":(OUT/"enabled").exists(),"running":running(),
            "boot":(HOME/".termux/boot/60-health33").is_file()}
    try:
        job = (OUT/"job.id").read_text().strip()
        p = subprocess.run(["termux-job-scheduler","--pending"],capture_output=True,
                           timeout=12,text=True)
        if p.returncode==0 and job.isdecimal():
            import re
            data["job"]=bool(re.search(r"(?<!\d)"+job+r"(?!\d)",p.stdout))
    except (OSError,subprocess.TimeoutExpired):
        pass
    if INDEX.exists():
        index = json.loads(INDEX.read_text().splitlines()[-1])
        data.update(choose(index,int(time.time()),first,int(limit)))
        data.update(at=int(dt.datetime.fromisoformat(index["exported_msk"]).timestamp()),
                    files=len(index.get("files",{})),issues=len(index.get("issues",{})),
                    version=index.get("version","?"))
    return data


if __name__=="__main__":
    try:
        print(json.dumps(main(sys.argv[1:]),ensure_ascii=False))
    except Exception as e:
        print(json.dumps({"error":"Проверка Termux: "+type(e).__name__}))
