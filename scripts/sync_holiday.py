
#!/usr/bin/env python3
"""把 holiday-cn 的节假日数据同步到华为 OBS：holiday/{年}.json。"""

import hashlib
import json
import os
import sys
import time
import urllib.error
import urllib.request
import certifi
from datetime import datetime, timedelta, timezone

UPSTREAM = os.environ.get(
    "HOLIDAY_UPSTREAM",
    "https://raw.githubusercontent.com/NateScarlet/holiday-cn/master"
)

PREFIX = "holiday/"
JSON_TYPE = "application/json; charset=utf-8"
TEXT_TYPE = "text/plain; charset=utf-8"


def log(message):
    """统一输出日志，并立即刷新，方便 GitHub Actions 实时查看。"""
    print(message, flush=True)


def fetch(url, retries=3):
    """下载文件；404 返回 None，其他失败重试后抛异常。"""
    last = None

    for i in range(retries):
        try:
            log(f"[UPSTREAM] 正在下载：{url}")

            req = urllib.request.Request(
                url,
                headers={"User-Agent": "beat-holiday-sync"}
            )

            with urllib.request.urlopen(req, timeout=30) as resp:
                content = resp.read()
                log(
                    f"[UPSTREAM] 下载成功：{url} "
                    f"（HTTP {resp.status}，{len(content)} 字节）"
                )
                return content

        except urllib.error.HTTPError as e:
            if e.code == 404:
                log(f"[UPSTREAM] 文件不存在（HTTP 404）：{url}")
                return None

            last = e
            log(f"[UPSTREAM] HTTP 请求失败：{e}")

        except Exception as e:
            last = e
            log(
                f"[UPSTREAM] 下载异常（第 {i + 1}/{retries} 次）："
                f"{type(e).__name__}: {e}"
            )

        if i < retries - 1:
            wait = 2 ** i
            log(f"[UPSTREAM] 等待 {wait} 秒后重试...")
            time.sleep(wait)

    raise RuntimeError(f"下载失败 {url}: {last}")


def validate(year, raw):
    """校验上游文件结构，通过返回 days 数量。"""
    log(f"[VALIDATE] 正在校验 {year}.json...")

    data = json.loads(raw)

    if data.get("year") != year:
        raise ValueError(
            f"year 不匹配：期望 {year}，实际 {data.get('year')}"
        )

    days = data.get("days")

    if not isinstance(days, list) or not days:
        raise ValueError("days 为空")

    for d in days:
        datetime.strptime(d["date"], "%Y-%m-%d")

        if not d.get("name") or not isinstance(d.get("isOffDay"), bool):
            raise ValueError(f"条目不合法：{d}")

    log(f"[VALIDATE] {year}.json 校验成功，共 {len(days)} 条记录")

    return len(days)


def sha256(b):
    return hashlib.sha256(b).hexdigest()


def remote_hash(client, bucket, key):
    """读取 OBS 上现有对象的 SHA256；不存在返回 None。"""

    log(f"[OBS] 正在检查远端文件：{key}")

    resp = client.getObject(
        bucket,
        key,
        loadStreamInMemory=True
    )

    log(f"[OBS] 文件检查响应：{key}，HTTP {resp.status}")

    if resp.status in (403, 404):
        log(f"[OBS] 远端文件不存在或不可读取，将尝试上传：{key}")
        return None

    if resp.status >= 300:
        raise RuntimeError(
            f"读取 OBS 失败 {key}: "
            f"{resp.status} {getattr(resp, 'errorCode', '')}"
        )

    result = sha256(resp.body.buffer)

    log(f"[OBS] 远端文件读取成功：{key}")

    return result


def upload(client, bucket, key, content, content_type, header_cls):
    """上传文件到 OBS。"""

    log(f"[OBS] 正在上传文件：{key}（{len(content)} 字节）")

    resp = client.putContent(
        bucket,
        key,
        content=content,
        headers=header_cls(contentType=content_type)
    )

    log(f"[OBS] 上传响应：{key}，HTTP {resp.status}")

    if resp.status >= 300:
        raise RuntimeError(
            f"上传 OBS 失败 {key}: "
            f"{resp.status} {getattr(resp, 'errorCode', '')}"
        )

    log(f"[OBS] 文件上传成功：{key}")


def sync_one(client, bucket, key, raw, content_type, header_cls):
    """内容有变化才上传，返回 True 表示已上传。"""

    log(f"[SYNC] 开始同步：{key}")

    local_hash = sha256(raw)
    log(f"[SYNC] 本地文件 SHA256：{local_hash}")

    remote = remote_hash(client, bucket, key)

    if remote == local_hash:
        log(f"[SYNC] 文件内容无变化，跳过上传：{key}")
        return False

    log(f"[SYNC] 文件内容有变化，准备上传：{key}")

    upload(
        client,
        bucket,
        key,
        raw,
        content_type,
        header_cls
    )

    return True


def run(client, bucket, header_cls, years):
    """执行节假日数据同步。"""

    lines = []

    for year in years:
        log(f"[SYNC] 开始处理年份：{year}")

        raw = fetch(f"{UPSTREAM}/{year}.json")

        if raw is None:
            lines.append(
                f"- {year}.json：上游暂无（正常，官方尚未公布）"
            )

            if year == years[0]:
                raise RuntimeError(
                    f"今年的文件 {year}.json 不存在，请检查上游"
                )

            continue

        n = validate(year, raw)

        changed = sync_one(
            client,
            bucket,
            f"{PREFIX}{year}.json",
            raw,
            JSON_TYPE,
            header_cls
        )

        lines.append(
            f"- {year}.json：{n} 条，"
            f"{'已更新' if changed else '无变化'}"
        )

    # MIT 要求保留版权和许可声明，一并放到 OBS
    log("[SYNC] 开始同步 LICENSE 文件...")

    lic = fetch(f"{UPSTREAM}/LICENSE")

    if lic:
        sync_one(
            client,
            bucket,
            f"{PREFIX}LICENSE-holiday-cn.txt",
            lic,
            TEXT_TYPE,
            header_cls
        )
    else:
        log("[SYNC] LICENSE 文件不存在，跳过")

    return lines


def main():
    from obs import ObsClient, PutObjectHeader

    bucket = os.environ["OBS_BUCKET"]

    log("[OBS] 正在初始化 OBS 客户端...")
    log(f"[OBS] Endpoint：{os.environ['OBS_ENDPOINT']}")
    log(f"[OBS] Bucket：{bucket}")
    log("[OBS] SSL 证书验证：已开启")

    client = ObsClient(
        access_key_id=os.environ["OBS_AK"],
        secret_access_key=os.environ["OBS_SK"],
        server=os.environ["OBS_ENDPOINT"],
        ssl_verify=certifi.where()
    )

    log("[OBS] OBS 客户端初始化完成")

    try:
        now = datetime.now(
            timezone(timedelta(hours=8))
        )

        years = [now.year, now.year + 1]

        log(f"[SYNC] 当前北京时间：{now.isoformat()}")
        log(f"[SYNC] 本次同步年份：{years}")

        lines = run(
            client,
            bucket,
            PutObjectHeader,
            years
        )

    finally:
        log("[OBS] 正在关闭 OBS 客户端...")
        client.close()
        log("[OBS] OBS 客户端已关闭")

    summary = "\n".join(lines)

    log("[SYNC] 所有同步任务完成")
    log(summary)

    path = os.environ.get("GITHUB_STEP_SUMMARY")

    if path:
        with open(path, "a", encoding="utf-8") as f:
            f.write("### 节假日同步\n" + summary + "\n")


if __name__ == "__main__":
    try:
        main()

    except Exception as e:
        log(
            f"[ERROR] 同步失败：{type(e).__name__}: {e}"
        )
        sys.exit(1)
