#!/usr/bin/env python3
"""把 holiday-cn 的节假日数据同步到华为 OBS：holiday/{年}.json。

- 只同步"今年"和"明年"两个文件（上游按国务院文件年份划分，12 月的日期可能出现在下一年的文件里）
- 明年的文件在官方公布前不存在（404），属于正常情况，直接跳过
- 内容和 OBS 上现有的一致就不重复上传
- 今年的文件下载或校验失败时以非 0 退出，让工作流变红并发邮件提醒
"""
import hashlib
import json
import os
import sys
import time
import urllib.error
import urllib.request
from datetime import datetime, timedelta, timezone

UPSTREAM = os.environ.get("HOLIDAY_UPSTREAM", "https://raw.githubusercontent.com/NateScarlet/holiday-cn/master")
PREFIX = "holiday/"
JSON_TYPE = "application/json; charset=utf-8"
TEXT_TYPE = "text/plain; charset=utf-8"


def fetch(url, retries=3):
    """下载；404 返回 None，其他失败重试后抛异常"""
    last = None
    for i in range(retries):
        try:
            req = urllib.request.Request(url, headers={"User-Agent": "beat-holiday-sync"})
            with urllib.request.urlopen(req, timeout=30) as resp:
                return resp.read()
        except urllib.error.HTTPError as e:
            if e.code == 404:
                return None
            last = e
        except Exception as e:  # 网络抖动等
            last = e
        time.sleep(2 ** i)
    raise RuntimeError(f"下载失败 {url}: {last}")


def validate(year, raw):
    """校验上游文件结构，通过返回 days 数量"""
    data = json.loads(raw)
    if data.get("year") != year:
        raise ValueError(f"year 不匹配：期望 {year}，实际 {data.get('year')}")
    days = data.get("days")
    if not isinstance(days, list) or not days:
        raise ValueError("days 为空")
    for d in days:
        datetime.strptime(d["date"], "%Y-%m-%d")
        if not d.get("name") or not isinstance(d.get("isOffDay"), bool):
            raise ValueError(f"条目不合法：{d}")
    return len(days)


def sha256(b):
    return hashlib.sha256(b).hexdigest()


def remote_hash(client, bucket, key):
    """OBS 上现有对象的 sha256；不存在返回 None"""
    resp = client.getObject(bucket, key, loadStreamInMemory=True)
    if resp.status in (403, 404):
        # 404：对象不存在；403：账号没有 ListBucket 权限时，不存在的对象也会返回 403。都当作"需要上传"，
        # 真正的权限问题会在上传时报错
        return None
    if resp.status >= 300:
        raise RuntimeError(f"读取 OBS 失败 {key}: {resp.status} {getattr(resp, 'errorCode', '')}")
    return sha256(resp.body.buffer)


def upload(client, bucket, key, content, content_type, header_cls):
    resp = client.putContent(bucket, key, content=content, headers=header_cls(contentType=content_type))
    if resp.status >= 300:
        raise RuntimeError(f"上传 OBS 失败 {key}: {resp.status} {getattr(resp, 'errorCode', '')}")


def sync_one(client, bucket, key, raw, content_type, header_cls):
    """内容有变化才上传，返回 True 表示已上传"""
    if remote_hash(client, bucket, key) == sha256(raw):
        return False
    upload(client, bucket, key, raw, content_type, header_cls)
    return True


def run(client, bucket, header_cls, years):
    lines = []
    for year in years:
        raw = fetch(f"{UPSTREAM}/{year}.json")
        if raw is None:
            lines.append(f"- {year}.json：上游暂无（正常，官方尚未公布）")
            if year == years[0]:
                raise RuntimeError(f"今年的文件 {year}.json 不存在，请检查上游")
            continue
        n = validate(year, raw)
        changed = sync_one(client, bucket, f"{PREFIX}{year}.json", raw, JSON_TYPE, header_cls)
        lines.append(f"- {year}.json：{n} 条，{'已更新' if changed else '无变化'}")
    # MIT 要求保留版权和许可声明，一并放到 OBS
    lic = fetch(f"{UPSTREAM}/LICENSE")
    if lic:
        sync_one(client, bucket, f"{PREFIX}LICENSE-holiday-cn.txt", lic, TEXT_TYPE, header_cls)
    return lines


def main():
    from obs import ObsClient, PutObjectHeader
    bucket = os.environ["OBS_BUCKET"]
    client = ObsClient(access_key_id=os.environ["OBS_AK"], secret_access_key=os.environ["OBS_SK"],
                       server=os.environ["OBS_ENDPOINT"], ssl_verify=True)  # SDK 默认不校验证书，显式打开
    try:
        now = datetime.now(timezone(timedelta(hours=8)))  # 北京时间
        lines = run(client, bucket, PutObjectHeader, [now.year, now.year + 1])
    finally:
        client.close()
    summary = "\n".join(lines)
    print(summary)
    path = os.environ.get("GITHUB_STEP_SUMMARY")
    if path:
        with open(path, "a", encoding="utf-8") as f:
            f.write("### 节假日同步\n" + summary + "\n")


if __name__ == "__main__":
    try:
        main()
    except Exception as e:
        print(f"同步失败：{e}", file=sys.stderr)
        sys.exit(1)
