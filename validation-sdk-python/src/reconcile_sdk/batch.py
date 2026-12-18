"""可选批量通道的逐条回执校验。完整验证后才返回连续成功条数，坏响应不确认任何记录。"""
from .codec import strict_loads
from .errors import TransportError


def confirmed_prefix(events, response):
    """同时校验下标和事件 ID，允许同 ID 重复记录；首条失败之后必须为 424 未尝试。"""
    items = response.get("items") if isinstance(response, dict) else None
    if not isinstance(items, list) or len(items) != len(events):
        raise TransportError("Incomplete batch receipt")
    count, failed = 0, False
    for index, (event, item) in enumerate(zip(events, items)):
        if (not isinstance(item, dict) or type(item.get("index")) is not int
                or item["index"] != index or item.get("eventId") != strict_loads(event.body)["eventId"]):
            raise TransportError("Mismatched batch receipt")
        code, receipt = item.get("errorCode"), item.get("receipt")
        if type(code) is not int:
            raise TransportError("Invalid batch code")
        if not failed and code == 0:
            if (not isinstance(receipt, dict) or not isinstance(receipt.get("id"), str)
                    or not receipt["id"] or receipt.get("status") not in ("ACCEPTED", "DUPLICATE")):
                raise TransportError("Invalid batch success")
            count += 1
        else:
            if receipt is not None or (code != 424 if failed else not 400 <= code <= 599):
                raise TransportError("Invalid batch failure")
            failed = True
    return count
