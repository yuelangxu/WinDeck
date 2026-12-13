"""Independent decimal oracle for preselected and user-entered rates. Excluded from the runtime."""
from decimal import Decimal as D,ROUND_HALF_EVEN

def make(out):
    rows=[]
    j=0
    while len(rows)<512:
        # Preserve the upstream fractional-rate behavior. Include negative and zero amounts.
        i=len(rows)
        people=(i*7)%10+1
        amount=D((j*7919+5107)%172903-17290)/100
        preset=('10%','15%','20%',None)[i%4]
        rate=D(preset[:-1])/100 if preset else D((j*293+11)%3751)/10000
        j+=1
        raw=amount*(1+rate)/people
        # Skip binary representation ambiguity at exact and near half-cent boundaries.
        if abs(raw*100-(raw*100).to_integral_value())>=D('.4999999'):continue
        rows.append([format(amount,'f'),preset or format(rate,'f'),str(people),format(raw.quantize(D('.01'),rounding=ROUND_HALF_EVEN),'f')])
    (out/'tip-reference.tsv').write_text(''.join('\t'.join(row)+'\n' for row in rows),encoding='ascii',newline='\n')
    return len(rows)
