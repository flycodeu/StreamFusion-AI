from fastapi.testclient import TestClient

from app.main import create_app
from app.settings import Settings


def test_runtime_reports_capabilities_without_simulation_fields(tmp_path) -> None:
    with TestClient(create_app(Settings(_env_file=None, work_dir=tmp_path))) as client:
        response = client.get("/capabilities")
        assert response.status_code == 200
        info = response.json()
        assert info["runningTasks"] == 0
        assert info["models"] == [
            {
                "code": "helmet_detector",
                "name": "安全帽检测",
                "scenarios": ["helmet_missing"],
            }
        ]
        assert "simulatedTasks" not in info
        assert client.post("/simulation/helmet", json={}).status_code == 404
