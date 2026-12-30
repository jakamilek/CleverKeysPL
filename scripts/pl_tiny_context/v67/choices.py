"""Known real words, synthetic five-way slates. No device or editor data."""
from collections import Counter
import sys
import re
from detect import Detector

# Each of the first two choices is correct in one context. Include decoys.
cases = [
    ('wiek wiem wieś wieki wieść','Nie _ kiedy przyjedziesz.','Jaki jest minimalny _ kierowcy?'),
    ('zalane zależne zadane znane zalety','To jest _ od pogody.','Po powodzi piwnice są _ wodą.'),
    ('wypowiedzą wprowadza prowadzi wyprowadza wypowiada','Nowy regulamin _ ważne zmiany.','Świadkowie _ się jutro w sądzie.'),
    ('morze może możesz moc mocno','Kto mi _ pomóc?','Jedziemy nad _ na wakacje.'),
    ('kąt kat kot katy konto','Dawniej wyroki wykonywał _.','Narysuj _ prosty.'),
    ('mamy mam dam mamę mama','Jutro _ być sam u lekarza.','Razem _ dość czasu.'),
    ('dom dym dam domy dno','Z komina leci gęsty _.','Kupiliśmy nowy _ z ogrodem.'),
    ('droga drogą drogi drogę dróg','Idziemy tą samą _.','Ta _ jest zamknięta.'),
    ('moja moją moje mojej moich','Rozmawiam z _ żoną.','To jest _ żona.'),
    ('laska łaska lasu lasem laskę','To wielka _ od Boga.','Drewniana _ stoi w kącie.'),
    ('paczki pączki paczkę paczka paczek','W tłusty czwartek jemy _.','Kurier dostarczył dwie _.'),
    ('sad sąd sądy sady sam','Sprawę rozpatrzy _ rejonowy.','Za domem rośnie jabłoniowy _.'),
    ('pomoc pomóc pomocy ponoc pomocna','Czy możesz mi _ w pracy?','Dziękuję za szybką _.'),
    ('tam tak ten dam nam','Odpowiedz _ lub nie.','Zostaw to _ gdzie było.'),
    ('brat brak brać bram bratki','Na razie _ nam czasu.','To mój młodszy _.'),
    ('prace pracę pracy praca pracą','Dostałem nową _ w banku.','Trwają _ remontowe.'),
    ('daje daję daj dajesz dają','Ja ci _ ostatnią szansę.','On _ mi prezent.'),
    ('będzie będę będą budę być','Ja jutro _ pracował w domu.','Ona _ na miejscu za godzinę.'),
    ('koń konto kąt kot koty','Otworzyłem _ w banku.','Na łące pasie się _.'),
    ('dane danie daje dam dnie','To moje ulubione _.','Wpisz swoje _ osobowe.')
]
options = {}
for group, a, b in cases:
    slate = group.split()
    assert len(set(slate)) == 5
    for word in slate[:2]:
        assert word not in options
        options[word] = sorted(set(slate)-{word})
model = Detector(sys.argv[1], options)
for full in (False,True):
    total = Counter()
    for i,(group,a,b) in enumerate(cases):
        x,y = group.split()[:2]
        for j,(sentence,correct,other) in enumerate([(a,y,x),(b,x,y)]):
            left,right = sentence.split('_')
            if not full:
                right = ''
            for original in (correct,other):
                t = left+original+right
                for m in re.finditer(r'\b\w+\b',t):
                    options.setdefault(m[0],[])
                row = next((p for off,w,p in model.scan(t) if off==len(left)),{})
                for cutoff in (2,4,6):
                    pick,score = row.get('near',(original,0))
                    chosen = pick if score > cutoff else original
                    outcome = ('kept' if chosen==correct else 'damaged') if original==correct else (
                        'fixed' if chosen==correct else 'missed' if original==chosen else 'wrong')
                    total[cutoff,outcome] += 1
                    if full and cutoff==4 and i<3:
                        print('CK67 example',i,j,original,chosen,outcome)
    for k in (2,4,6):
        print('CK67 result',sys.argv[1],full,k,*[total[k,o] for o in ('fixed','wrong','missed','kept','damaged')])
