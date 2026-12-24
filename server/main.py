import os
import re
import secrets
from datetime import date, datetime, time
from typing import Annotated, Literal
from zoneinfo import ZoneInfo
from fastapi import Depends, FastAPI, HTTPException
from fastapi.security import HTTPAuthorizationCredentials, HTTPBearer
from pydantic import BaseModel, ConfigDict, Field, model_validator, field_validator
from engine import Store
from research import Research, SOURCES
from sources import REPORTS, ForecastLimited

def authorized(credentials: HTTPAuthorizationCredentials = Depends(HTTPBearer(auto_error=False))):
    key=os.getenv("APP_TOKEN","")
    if not key or not credentials or not secrets.compare_digest(credentials.credentials.encode(), key.encode()):
        raise HTTPException(401,"A valid app token is required", headers={"WWW-Authenticate":"Bearer"})

app=FastAPI(title="Marqicci Daybook",version="0.5.0",dependencies=[Depends(authorized)])
store=Store()
research=Research()


@app.get("/v1/status", tags=["Operations"])
def status():
    """Inspect configuration and today's saved publications without starting a job or contacting providers."""
    prefs = store.prefs()
    day = datetime.now(ZoneInfo(prefs["zone"])).date()
    saved = {report["kind"]: report for report in store.day(day.isoformat())}
    reports = []
    for kind in REPORTS:
        rule = prefs["schedule"][kind]
        scheduled = rule["enabled"] and day.isoweekday() in rule.get("weekdays", range(1,8))
        report = saved.get(kind, {})
        reports.append({"kind": kind, "title": rule["title"], "scheduled": scheduled,
                        "time": rule["time"], "updated": report.get("updated", ""),
                        "gaps": len(report.get("gaps", []))})
    return {"version": app.version, "date": day.isoformat(), "zone": prefs["zone"],
            "registries": list(SOURCES), "reports": reports}


class ResearchQuery(BaseModel):
    model_config = ConfigDict(extra="forbid", str_strip_whitespace=True)
    query: str = Field(min_length=2, max_length=200)
    mode: Literal["auto","works","datasets","both"] = "auto"
    limit: int = Field(default=6, ge=1, le=10, strict=True)

    @field_validator("query")
    @classmethod
    def words(cls, value):
        if not any(c.isalnum() for c in value):
            raise ValueError("Enter a topic or author")
        return value


class ResearchStep(BaseModel):
    source: str
    status: Literal["live", "cached", "stale", "rate limited", "busy", "timeout", "unavailable"]
    count: int
    retrieved: str


class Reference(BaseModel):
    title: str
    source: str
    kind: str
    year: str
    by: str
    doi: str
    url: str


class ResearchReport(BaseModel):
    steps: list[ResearchStep]
    fallback: bool
    degraded: bool
    results: list[Reference]


@app.post("/v1/research", response_model=ResearchReport, tags=["Research"])
def discover(request: ResearchQuery):
    """Look up DOI metadata. Auto tries a second registry if the first has no results.

    Works searches Crossref, datasets searches DataCite, and both queries both in parallel.
    Inspect steps for coverage and freshness. Results are reading leads, not verified claims.
    """
    return research.search(request.query, request.mode, request.limit)

class Item(BaseModel):
    title: str=Field(min_length=1,max_length=100)
    time: str=Field(pattern=r"^(?:[01]\d|2[0-3]):[0-5]\d$")
    enabled:bool
    notify:bool
    weekdays: list[Annotated[int, Field(strict=True, ge=1, le=7)]] = Field(default_factory=lambda: list(range(1,8)), min_length=1, max_length=7)
    prompts: list[Annotated[str, Field(min_length=1, max_length=100)]] = Field(default_factory=lambda: ["Notes","Next step"], min_length=1, max_length=8)

    @model_validator(mode="after")
    def unique_fields(self):
        if any(prompt != prompt.strip() for prompt in self.prompts):
            self.prompts = [prompt.strip() for prompt in self.prompts]
        if "" in self.prompts or len(set(self.prompts)) != len(self.prompts):
            raise ValueError("Session prompts must be distinct and nonempty")
        if len(set(self.weekdays)) != len(self.weekdays):
            raise ValueError("Repeat days must be distinct")
        return self

class Settings(BaseModel):
    model_config=ConfigDict(extra="forbid")
    zone:str
    lat:float=Field(ge=-90,le=90)
    lon:float=Field(ge=-180,le=180)
    swimStart:str=Field(pattern=r"^(?:[01]\d|2[0-3]):[0-5]\d$")
    swimEnd:str=Field(pattern=r"^(?:[01]\d|2[0-3]):[0-5]\d$")
    length:int=Field(ge=1,le=40)
    topics:list[Literal["AI models","Developer tools","Robotics"]]=Field(max_length=3)
    repos:list[str]=Field(max_length=20)
    orgs:list[str]=Field(max_length=8)
    accounts:list[str]=Field(max_length=20)
    sources:dict[str,bool]
    schedule:dict[str,Item]
    @model_validator(mode="after")
    def valid(self):
        try: ZoneInfo(self.zone)
        except Exception as e: raise ValueError("Invalid IANA timezone") from e
        if self.swimEnd<=self.swimStart: raise ValueError("Window must end later on the same day")
        for values,pattern in [(self.repos,r"[\w.-]+/[\w.-]+"),(self.orgs,r"[\w-]+"),(self.accounts,r"[A-Za-z0-9_]{1,15}")]:
            if any(not re.fullmatch(pattern,v) or ".." in v for v in values): raise ValueError("Invalid follow list")
        if not set(REPORTS)|{"journal"} <= set(self.schedule): raise ValueError("Missing recurring items")
        return self

@app.get("/v1/preferences")
def preferences(): return store.prefs()

@app.put("/v1/preferences")
def update(value:Settings):
    p=value.model_dump(exclude_unset=True); store.save(p); return p

@app.post("/v1/tick")
def tick(): return store.tick()

@app.get("/v1/days/{day}")
def day_book(day:date): return {"date":day,"reports":store.day(day.isoformat())}

@app.post("/v1/days/{day}/refresh/{kind}")
def refresh(day:date,kind:str):
    p=store.prefs()
    if kind not in REPORTS: raise HTTPException(404,"Unknown report")
    if day!=datetime.now(ZoneInfo(p["zone"])).date(): raise HTTPException(409,"Archived editions are read-only")
    try: result=store.generate(day.isoformat(),kind,p,force=True)
    except ForecastLimited as exc:
        raise HTTPException(429,"Forecast provider busy. Previous report retained.",
                            headers={"Retry-After":str(exc.seconds)}) from exc
    except Exception as exc: raise HTTPException(503,"Refresh failed. Last successful report retained.") from exc
    if result is None: raise HTTPException(409,"Generation in progress. Sync again shortly.")
    return result

