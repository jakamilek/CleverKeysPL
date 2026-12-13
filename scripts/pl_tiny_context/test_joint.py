"""Small deterministic tests without corpora or model weights, except local lex.tsv."""
import unittest
from joint import decisions, gates, objective, select, np
from scipy.sparse import csr_matrix
from scipy.optimize import check_grad

class Tests(unittest.TestCase):
    def test_loss(self):
        a=csr_matrix([[1.,0.],[1.,1.],[2.,-1.],[0.,1.]])
        y=np.array([[.33,.67],[1.,0.]])
        error=check_grad(lambda x:objective(x,a,y)[0],lambda x:objective(x,a,y)[1],np.array([.1,.2]))
        self.assertLess(error,1e-5)

    def test_no_late_comma_on_other_candidate(self):
        p=np.array([[[.06,.02],[.01,.91]]])
        j,a=decisions(p,.95,.9)
        self.assertEqual((j.item(),a.item()),(0,False))
        j,a=decisions(p,.9,.9)
        self.assertEqual((j.item(),a.item()),(1,True))

    def test_manual(self):
        weights=np.zeros(2**19)
        limits=(0.,0.)
        self.assertEqual(select(weights,[],['ze','że'],limits),('ze',False))
        self.assertEqual(select(weights,['Wiem',','],['ze','że'],limits,True),('ze',False))
        self.assertEqual(select(weights,['Wiem'],['że','ze'],limits,True),('że',True))

        self.assertEqual(select(weights,['Wiem'],['że','ze'],(1.1,1.1),True,.4),('że',True))

    def test_low_support(self):
        self.assertEqual(gates([(['x'],'y',True,['x','y'])],np.array([[[0.,0.],[0.,1.]]])),(1.1,1.1))

if __name__=='__main__':
    unittest.main()
