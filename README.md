# Servidor HTTP concurrente

Práctica 3 de **Redes de Computadoras II**: un servidor HTTP escrito en Java con sockets TCP (`ServerSocket`), sin bibliotecas de servidor web.

- Atiende peticiones **GET, POST, PUT y DELETE** (y HEAD).
- Entrega recursos de **5 tipos MIME**: HTML, texto plano, JSON, JPEG y PDF.
- Es **concurrente** y limita la atención a **100 clientes simultáneos** con un pool de hilos (`ThreadPoolExecutor`).

## Estructura

```
src/
  ServidorHTTP.java        Servidor: pool de hilos, métodos HTTP y tipos MIME
  Peticion.java            Lectura de la petición (línea inicial, encabezados y cuerpo)
  PruebaConcurrencia.java  Lanza N clientes a la vez para probar el límite de 100
www/                       Raíz del sitio (recursos que sirve el servidor)
  index.html  texto.txt  datos.json  imagen.jpg  documento.pdf
```

## Ejecución

Requiere JDK 11 o superior. Desde la carpeta del proyecto:

```bash
javac -d bin src/*.java
java -cp bin ServidorHTTP          # puerto 8000 (se puede pasar otro como argumento)
```

Después abre <http://localhost:8000> en el navegador.

## Métodos

| Método | Qué hace | Respuestas |
|---|---|---|
| GET / HEAD | Entrega el archivo con su tipo MIME; `/formulario?...` muestra los parámetros | 200, 404, 403 |
| POST | Formulario: muestra los datos y los guarda en `www/registros.txt`. Otro contenido: crea un archivo nuevo | 200, 201 |
| PUT | Crea o reemplaza el archivo en la ruta indicada | 201, 200, 409 |
| DELETE | Borra el archivo | 200, 404, 409 |
| Otro | No admitido | 501 |

Ejemplos con `curl`:

```bash
curl -i http://localhost:8000/datos.json
curl -d "nombre=Ana&comentario=hola" http://localhost:8000/formulario
curl -X PUT -H "Content-Type: text/plain" --data "hola" http://localhost:8000/notas/n1.txt
curl -X DELETE http://localhost:8000/notas/n1.txt
```

## Concurrencia

El pool tiene 100 hilos y una cola de espera de 50 conexiones. Cuando los 100 hilos están ocupados, las conexiones nuevas esperan en la cola; si la cola también se llena, el servidor responde `503 Service Unavailable`.

Para probarlo, con el servidor en marcha:

```bash
java -cp bin PruebaConcurrencia 150 2000   # 150 clientes, cada uno tarda 2 s en ser atendido
```

Los primeros 100 clientes terminan en unos 2 s y los otros 50 en unos 4 s, porque esperan a que se libere un hilo. Con 220 clientes, 150 se atienden y 70 reciben 503.

La ruta `/estado` devuelve en JSON el número de clientes activos y atendidos.
