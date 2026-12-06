import socket
from contextlib import suppress

from django.urls import reverse_lazy

from app.config.settings import PROJECT_DIR, Settings
from app.console.secret import signing_key
from app.resources.linux_network import kernel_addresses

NODE = Settings()
SECRET_KEY = signing_key(NODE.work_dir, NODE.environment)
DEBUG = False
ALLOWED_HOSTS = ["localhost", "127.0.0.1", "[::1]", socket.gethostname()]
if NODE.host not in {"0.0.0.0", "::"}:
    ALLOWED_HOSTS.append(f"[{NODE.host}]" if ":" in NODE.host else NODE.host)
else:
    addresses = {ip for group in kernel_addresses().values() for ip in group}
    with suppress(socket.gaierror):
        addresses.update(str(info[4][0]) for info in socket.getaddrinfo(socket.gethostname(), None))
    ALLOWED_HOSTS.extend(f"[{ip}]" if ":" in ip else ip for ip in addresses)
ALLOWED_HOSTS.extend(host.strip() for host in NODE.allowed_hosts.split(",") if host.strip())
INSTALLED_APPS = [
    "unfold",
    "django.contrib.admin",
    "django.contrib.auth",
    "django.contrib.contenttypes",
    "django.contrib.sessions",
    "django.contrib.messages",
    "django.contrib.staticfiles",
    "app.accounts.apps.AccountsConfig",
    "app.console",
    "app.environment",
    "app.logs",
    "app.resources",
    "app.tasks",
]
MIDDLEWARE = [
    "app.diagnostics.middleware.RequestLog",
    "django.middleware.security.SecurityMiddleware",
    "whitenoise.middleware.WhiteNoiseMiddleware",
    "django.contrib.sessions.middleware.SessionMiddleware",
    "django.middleware.common.CommonMiddleware",
    "django.middleware.csrf.CsrfViewMiddleware",
    "django.contrib.auth.middleware.AuthenticationMiddleware",
    "app.accounts.sessions.CurrentSession",
    "django.contrib.messages.middleware.MessageMiddleware",
    "django.middleware.clickjacking.XFrameOptionsMiddleware",
]
LOGIN_REDIRECT_URL = "/node/"
LOGOUT_REDIRECT_URL = "/node/login/"
ROOT_URLCONF = "app.console.urls"
TEMPLATES = [
    {
        "BACKEND": "django.template.backends.django.DjangoTemplates",
        "DIRS": [PROJECT_DIR / "app/console/templates"],
        "APP_DIRS": True,
        "OPTIONS": {
            "context_processors": [
                "django.template.context_processors.request",
                "django.contrib.auth.context_processors.auth",
                "django.contrib.messages.context_processors.messages",
            ]
        },
    }
]
DATABASES = {
    "default": {
        "ENGINE": "django.db.backends.mysql",
        "NAME": NODE.mysql_database,
        "USER": NODE.mysql_user,
        "PASSWORD": NODE.mysql_password.get_secret_value() if NODE.mysql_password else "",
        "HOST": NODE.mysql_host,
        "PORT": NODE.mysql_port,
        "OPTIONS": {
            "charset": "utf8mb4",
            "connect_timeout": 3,
            "read_timeout": 5,
            "write_timeout": 5,
            **(
                {"ssl": {"ca": str(NODE.mysql_ca)}, "ssl_mode": "VERIFY_IDENTITY"}
                if NODE.mysql_ca
                else {}
            ),
        },
    }
}
AUTH_USER_MODEL = "accounts.NodeUser"
AUTHENTICATION_BACKENDS = ["app.accounts.auth.NodeBackend"]
AUTH_PASSWORD_VALIDATORS = [{"NAME": "app.accounts.models.NodePasswordPolicy"}]
SESSION_COOKIE_AGE = 8 * 3600
SESSION_COOKIE_SECURE = CSRF_COOKIE_SECURE = bool(NODE.tls_cert)
SESSION_COOKIE_NAME = "__Host-sf_node" if SESSION_COOKIE_SECURE else "sf_node"
SESSION_COOKIE_SAMESITE = CSRF_COOKIE_SAMESITE = "Strict"
LANGUAGE_CODE = "zh-hans"
TIME_ZONE = "Asia/Shanghai"
USE_TZ = True
DEFAULT_AUTO_FIELD = "django.db.models.BigAutoField"
STATIC_URL = "/node/static/"
STATIC_ROOT = NODE.work_dir / "static"
STATIC_ROOT.mkdir(parents=True, exist_ok=True)
WHITENOISE_USE_FINDERS = True
LOGGING_CONFIG = None
UNFOLD = {
    "DASHBOARD_CALLBACK": "app.resources.views.dashboard",
    "SITE_TITLE": "StreamFusion 节点控制台",
    "SITE_HEADER": "StreamFusion",
    "SITE_SUBHEADER": "算法节点",
    "SITE_SYMBOL": "dns",
    "SITE_URL": None,
    "ENVIRONMENT": "app.console.site.environment_badge",
    "THEME": "light",
    "COLORS": {
        "primary": {
            "50": "#eff6ff",
            "100": "#dbeafe",
            "200": "#bfdbfe",
            "300": "#93c5fd",
            "400": "#60a5fa",
            "500": "#3b82f6",
            "600": "#2563eb",
            "700": "#1d4ed8",
            "800": "#1e40af",
            "900": "#1e3a8a",
            "950": "#172554",
        }
    },
    "SHOW_HISTORY": True,
    "SIDEBAR": {
        "show_search": False,
        "show_all_applications": False,
        "navigation": [
            {
                "title": "",
                "collapsible": False,
                "items": [
                    {
                        "title": "资源总览",
                        "icon": "dashboard",
                        "link": reverse_lazy("admin:index"),
                    },
                    {
                        "title": "节点任务",
                        "icon": "assignment",
                        "link": reverse_lazy("admin:node_tasks"),
                    },
                ],
            },
            {
                "title": "系统管理",
                "icon": "settings",
                "collapsible": True,
                "items": [
                    {
                        "title": "环境配置",
                        "icon": "tune",
                        "link": reverse_lazy("admin:environment"),
                    },
                    {
                        "title": "运行日志",
                        "icon": "terminal",
                        "link": reverse_lazy("admin:node_logs"),
                    },
                    {
                        "title": "账号管理",
                        "icon": "manage_accounts",
                        "link": reverse_lazy("admin:accounts_nodeuser_changelist"),
                        "permission": "app.console.site.can_manage_accounts",
                    },
                ],
            },
        ],
    },
}
