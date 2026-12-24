"""Serve the real app to an isolated emulator with deterministic registry responses."""
import uvicorn
import main
from research import CROSSREF, Research


def fixture(source, query):
    if source == CROSSREF or query != "motor study":
        return {"message": {"items": []}}
    return {"data": [{
        "id": "10.1234/test-fixture",
        "attributes": {
            "titles": [{"title": "Motor study fixture"}],
            "types": {"resourceTypeGeneral": "Dataset"},
            "publicationYear": 2026,
        },
    }]}


if __name__ == "__main__":
    main.research = Research(fixture)
    uvicorn.run(main.app, host="127.0.0.1", port=18731)
