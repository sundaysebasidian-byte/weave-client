import unittest
from bench import frames, nearest
class Test(unittest.TestCase):
 def test_frames(self):
    x=frames('---PROFILEDATA---\nFlags,FrameCompleted,IntendedVsync,FrameDeadline,\n0,12000001,1,10000001,\n0,12000001,1,10000001,\n1,14000001,1,10000001,\n0,80000001,70000001,90000001,\n---PROFILEDATA---')
    self.assertEqual((x['frames'],x['p95_ms'],x['missed_deadline_pct']),(2,12,50))
 def test_missing(self): self.assertIsNone(frames('inaccessible')['missed_deadline_pct'])
 def test_nearest(self):self.assertEqual(nearest([1,3,2],.95),3)
