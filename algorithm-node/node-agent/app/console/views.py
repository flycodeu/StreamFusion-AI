from django.http import HttpRequest, HttpResponse
from django.middleware.csrf import get_token
from django.views.decorators.http import require_GET

from app.config.settings import PROJECT_DIR

_INDEX_FILE = PROJECT_DIR / "app/console/static/webui/index.html"


@require_GET
def spa_entry(request: HttpRequest, subpath: str = "") -> HttpResponse:
    get_token(request)
    if not _INDEX_FILE.is_file():
        return HttpResponse(
            "Node console UI assets not built. Run pnpm --dir ../node-web run build.",
            status=503,
            content_type="text/plain; charset=utf-8",
        )
    html = _INDEX_FILE.read_text(encoding="utf-8")
    response = HttpResponse(html, content_type="text/html; charset=utf-8")
    response["Cache-Control"] = "no-store, no-cache, must-revalidate"
    response["Pragma"] = "no-cache"
    return response
