from django.apps import AppConfig


class AccountsConfig(AppConfig):
    name = "app.accounts"
    verbose_name = "节点账号"

    def ready(self) -> None:
        from app.accounts import sessions  # noqa: F401
