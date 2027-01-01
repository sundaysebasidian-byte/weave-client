"""Strict join of one genuine navigation observation and one owned capture."""
def combine(label,page,row,picture,upper):
    assert set(row)=={"page","dispatchMs","semanticMs","semanticObserved","axResult","singleDispatch","beforeTargetVisible"}
    assert row["page"]==page and row["semanticObserved"] is True and row["singleDispatch"] is True and row["beforeTargetVisible"] is False
    assert type(row["axResult"]) is int and row["axResult"] in (0,-25204)
    assert set(picture)=={"image","sha256","captureMs"} and not (set(row)&set(picture))
    assert 0<=row["dispatchMs"]<=row["semanticMs"]<=upper and picture["captureMs"]>=0
    return {"label":label,**row,**picture,"observedPostActionCaptureUpperBoundMs":upper,
      "opticalMetricBoundary":"actual own-window completed capture upper bound; AX semantic acknowledgement and raw result separate"}
def selftest():
    row={"page":"routes","dispatchMs":2.4,"semanticMs":3.0,"semanticObserved":True,"axResult":0,
         "singleDispatch":True,"beforeTargetVisible":False}
    picture={"image":"fixture.png","sha256":"fixture-only","captureMs":1.0}
    expected=combine("example","routes",row,picture,5.0)
    assert expected["page"]=="routes" and expected["label"]=="example"
    assert combine("example","routes",dict(row,axResult=-25204),picture,5.0)["axResult"]==-25204
    controls=[]
    for name,r,p,u in [
        ("wrong page",dict(row,page="settings"),picture,5.0),
        ("stale prior page",dict(row,beforeTargetVisible=True),picture,5.0),
        ("nonzero unobserved",dict(row,axResult=-25204,semanticObserved=False),picture,5.0),
        ("wrong AX error",dict(row,axResult=-25201),picture,5.0),
        ("duplicate dispatch",dict(row,singleDispatch=False),picture,5.0),
        ("conflicting picture field",row,dict(picture,page="settings"),5.0),
        ("impossible timing",row,picture,1.0)]:
        try:combine("example","routes",r,p,u)
        except AssertionError:controls.append(name)
        else:raise AssertionError(name)
    return controls
if __name__=="__main__":
    print("offline navigation join controls",selftest())
