import sys,unittest
sys.path.insert(0,"app/src/main/assets")
import relay

def samples(t):
    iso=relay.dt.datetime.fromtimestamp(t,relay.TZ).isoformat()
    return {"stats":{"HUAWEI_ACTIVITY_SAMPLE":{"HEART_RATE":[1,60,60,60,60,iso]}}}

class RuleTests(unittest.TestCase):
    def select(self,a,b,priority="W4"):
        idx={"days":{"d":{"W4":samples(a),"Fit5":samples(b)}}}
        return relay.choose(idx,10000,priority,10)["selected"]
    def test_priority(self):
        self.assertEqual(self.select(9400,9999),"W4")
        self.assertEqual(self.select(9999,9400,"Fit5"),"Fit5")
    def test_missing(self):
        self.assertEqual(self.select(9000,9999),"Fit5")
        self.assertEqual(self.select(10060,5000),"")
        self.assertEqual(relay.choose({},10000,"W4",10)["selected"],"")
    def test_zero_steps_cannot_replace_pulse(self):
        x=samples(9999)
        d=x["stats"]["HUAWEI_ACTIVITY_SAMPLE"]
        d["STEPS"]=d.pop("HEART_RATE")
        d["STEPS"][4]=0
        self.assertEqual(relay.choose({"days":{"d":{"W4":x}}},10000,"W4",5)["selected"],"")
