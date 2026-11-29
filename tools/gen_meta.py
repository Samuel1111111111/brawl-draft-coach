import json, re, sys, html
src = open(sys.argv[1]).read()
table = re.search(r"DEFAULT_DATA = `(.*?)`;", src, re.S).group(1).strip()
brawlers = []
for line in table.splitlines():
    n, c, r, t, tags = (line.split("|") + [""])[:5]
    brawlers.append({"name": html.unescape(n), "cls": c, "r": int(r), "tier": t,
                     "tags": [x for x in tags.split(",") if x]})
# es = nombre en el juego en español (los marcados con ? hay que confirmarlos)
maps = [
 ("gem","Mina rocosa","Hard Rock Mine",1,2),("gem","Arcade de cristal","Crystal Arcade",1,1),
 ("gem","Doble remolino","Double Swoosh",1,1),("gem","Socavón","Undermine",2,0),
 ("gem","Fuerte de gemas","Gem Fort",1,1),("gem","Última parada","Last Stop",1,0),
 ("ball","Escenario central","Center Stage",0,0),("ball","Sueños de pinball","Pinball Dreams",1,1),
 ("ball","Campos furtivos","Sneaky Fields",0,2),("ball","Triple regate","Triple Dribble",1,1),
 ("ball","Súper playa","Super Beach",1,1),
 ("heist","Zona segura","Safe Zone",1,0),("heist","Patata caliente","Hot Potato",1,1),
 ("heist","Cañón Kabum","Kaboom Canyon",1,1),("heist","Un puente lejano","Bridge Too Far",1,0),
 ("bounty","Estrella fugaz","Shooting Star",0,1),("bounty","Escondite","Hideout",1,1),
 ("bounty","Pastel de capas","Layer Cake",2,0),("bounty","Temporada seca","Dry Season",1,1),
 ("zone","Escarabajos en duelo","Dueling Beetles",1,1),("zone","Anillo de fuego","Ring of Fire",1,0),
 ("zone","Negocio abierto","Open Business",1,0),("zone","Estrategias paralelas","Parallel Plays",1,0),
 ("ko","La roca de Belle","Belle's Rock",1,1),("ko","Al descubierto","Out in the Open",0,0),
 ("ko","Fénix llameante","Flaring Phoenix",1,1),("ko","Barranco del brazo de oro","Goldarm Gulch",1,0),
 ("ko","Nuevos horizontes","New Horizons",0,1),
]
out = {"version": "2026-11-29",
       "notes": "Editar tiers/tags tras cada parche. open: 0 abierto,1 medio,2 cerrado. bush: 0-2.",
       "brawlers": brawlers,
       "maps": [{"mode":m,"name":es,"en":en,"open":o,"bush":b} for m,es,en,o,b in maps]}
json.dump(out, open(sys.argv[2],"w"), ensure_ascii=False, indent=1)
print(len(brawlers), "brawlers,", len(maps), "maps")
