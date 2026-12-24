"""Read things back out of the web pages."""

import re

_OPEN_GROUPS = "important|today|coming-up|any-time"


def open_tasks(html: str) -> str:
    """The rows on the main list, leaving out routines and the folded lists."""
    return "".join(
        re.findall(rf'<ul class="tasks" data-group="(?:{_OPEN_GROUPS})">.*?</ul>', html, re.S)
    )


def group(html: str, name: str) -> str:
    """The rows of one group on the main list, or of one folded list."""
    found = re.search(
        rf'<ul class="[\w-]+" (?:data-group="{name}"|id="{name}-tasks")[^>]*>.*?</ul>', html, re.S
    )
    return found[0] if found else ""


def titles(rows: str) -> list[str]:
    return re.findall(r'class="title"[^>]*>(.*?)</(?:a|span)>', rows)
