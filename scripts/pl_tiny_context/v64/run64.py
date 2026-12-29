"""One reproducible public evaluation per job."""
import sys
import data64
if __name__=='__main__':
    key=sys.argv[1]
    train,validation,tests=data64.build()
    if key in ('polbert','basev2','small'):
        from learn64 import train_models
        train_models(key,train,validation,tests)
    else:
        from ready64 import restored
        restored(key,validation,tests)
