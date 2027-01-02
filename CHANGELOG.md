# Cambios

Cada versión tiene su [release en GitHub](https://github.com/daviddoc/DOCFilesPlus/releases) con estas mismas notas. Las de la versión en preparación van en «Sin publicar» y, al publicar, pasan a su número.

## [Sin publicar]

### Nuevas funcionalidades

- **Extraer aquí y borrar el comprimido**, en ⋮. Va a la papelera, y solo si ha salido todo. «Deshacer» lo devuelve.
- **Agrupar una carpeta por la fecha de la foto**, en el menú de ordenar. En las carpetas del dispositivo.

### Correcciones de errores

- Si Android cerraba la app mientras intercambiabas nombres o cambiabas las mayúsculas, un archivo podía quedar oculto con un nombre provisional. Ahora recupera su nombre al volver a abrir la app o, si ya lo tiene otro, queda a la vista.
- Un comprimido con un nombre repetido o una ruta peligrosa no se podía extraer, y los enlaces se dejaban fuera sin decirlo. Ahora sale todo lo demás y se dice qué falta.

## [1.11.2] - 2026-12-30

### Correcciones de errores

- Si borran desde otro equipo la carpeta que tienes abierta, al actualizar ya no se queda la lista antigua: sube a la primera carpeta que siga existiendo y lo dice.
- Si no se puede actualizar una carpeta, por ejemplo sin conexión, avisa de que la lista puede ser antigua.

## [1.11.1] - 2026-12-30

### Mejoras

- Si una copia lleva 30 segundos sin avanzar, lo avisa y sigue intentándolo.
- Los restos «docfiles-parte-…» de una subida cortada se ven en el servidor, para poder borrarlos.
- Capturas de la ayuda al día.

### Correcciones de errores

- El certificado de un servidor se comprueba también antes de crear, duplicar, mover, cambiar el nombre y borrar.

## [1.11.0] - 2026-12-30

### Nuevas funcionalidades

- **Comprimir en partes** («.zip.001», «.7z.001»…) del tamaño que quieras, con el mismo formato que en DOCFiles de escritorio.
- **Nivel de compresión:** sin comprimir, rápido, normal o máximo.
- **Comprobar al terminar** que el comprimido se puede extraer (activado de entrada).
- **Comprimir en TAR.GZ.**
- **Los 7Z con contraseña ocultan también los nombres** de lo que llevan dentro.
- **Abrir y extraer TAR.BZ2, TAR.XZ y TAR.ZST.**
- **Comprobar un comprimido** que ya tienes, desde ⋮, sin extraerlo.
- **Abrir y extraer comprimidos divididos** («.zip.001», «.7z.001», «.z01», «.r00» y «.part1.rar»), tocando cualquiera de sus partes. Si falta una, dice cuál.
- **Cambiar el nombre de un favorito** sin tocar la carpeta: mantenlo pulsado en la barra lateral.

### Mejoras

- La tira de pestañas solo se ve cuando hay más de una.
- Con dos paneles la cabecera es más baja y no repite la ruta.
- Iconos más claros para copiar o mover al otro panel, separados del resto.
- Menús de ⋮ agrupados y «Borrar» para siempre en rojo.
- Al comprimir, «Nivel» y «Partes» con su nombre, y aviso de que la contraseña no se puede recuperar.
- Ajustes ordenados por apartados.
- «Móvil» ya no viene repetido en favoritos.
- Fechas en español aunque el dispositivo esté en otro idioma.
- La papelera explica dónde queda lo borrado de cada servicio.
- **Más seguridad:** se recuerda el certificado de tus servidores y no se envía nada si cambia; las contraseñas se escriben ocultas; otras apps no pueden abrir rutas de tus conexiones.
- **Más rapidez** al ordenar, buscar y copiar carpetas de un servidor.
- En SMB y FTP cada archivo subido se vuelve a descargar para comprobarlo (gasta el doble de datos).

### Correcciones de errores

- Un RAR en varias partes guardado en OneDrive u otro servidor no se podía extraer: solo se descargaba la primera.
- Al mover entre sitios, el original se queda si la copia no se ha podido comprobar o si ha cambiado mientras tanto.
- Subir, mover o duplicar en una nube ya no puede pisar algo con el mismo nombre que haya aparecido entretanto.
- Una descarga de un documento de Google que se corta no deja un archivo a medias.

## [1.10.0] - 2026-12-30

### Nuevas funcionalidades

- **Dos paneles en la tableta,** cada uno con sus pestañas, su ruta y su vista: uno encima del otro en vertical y lado a lado en horizontal. Lo seleccionado se copia o se mueve al otro con un botón, o arrastrándolo. Se puede volver a un solo panel desde ⋮.
- **Renombrado por pasos, como en DOCFiles de escritorio:** buscar y reemplazar, insertar, quitar, numerar, poner la fecha (también la de la foto), mayúsculas y plantillas. Cada paso se puede desactivar o reordenar. Se pueden excluir o escribir nombres a mano, incluir lo de dentro de las carpetas y guardar combinaciones.
- **Propiedades completas:** tamaño y contenido de las carpetas, espacio libre, datos de fotos, vídeos y documentos, y comprobación MD5, SHA-1 y SHA-256.
- **Carpetas siempre de la A a la Z:** van arriba por nombre y el orden elegido afecta solo a los archivos. Se activa en el menú de ordenar o en Ajustes.
- **Vista previa** de CSV y TSV como tabla, LibreOffice (ODT, ODS y ODP), RTF y EPUB.

### Mejoras

- La vista previa colorea el código y ordena el JSON.
- En una pantalla ancha, el renombrado pone los pasos a un lado y los nombres al otro.

### Problemas conocidos

- La fecha de la foto y el espacio libre solo se saben de lo que está en el dispositivo.

## [1.9.0] - 2026-12-29

### Mejoras

- **Los iconos de la app son los de Breeze**, con el grosor de los anteriores.
- **Dentro de un comprimido**, la pestaña y la ruta salen en ámbar y con su icono, como en DOCFiles de escritorio.
- **Las fechas, como en DOCFiles de escritorio:** lo cambiado hace menos de una hora dice «Ahora mismo» o «Hace 7 minutos». Los grupos son Hoy, Ayer, Esta semana, La semana pasada, Este mes, El mes pasado y, más atrás, por meses.
- En una carpeta agrupada, cambiar el orden ya no la desagrupa: ordena dentro de cada grupo.
- Al ordenar por fecha, las carpetas también van por fecha, y no siempre de la A a la Z.
- En la barra de abajo, Borrar va en rojo y ⋮ a la derecha del todo. Comprimir pasa al menú ⋮.
- Al sobrescribir o combinar se ve la ruta de cada archivo, como «tres/dos/uno.xlsx», y no solo su nombre.

### Correcciones de errores

- Ordenar por fecha podía fallar por unas horas cuando una nube da la hora con otro huso.
- Con la letra grande del móvil se cortaba el texto de algunos botones al sobrescribir y combinar.

## [1.8.0] - 2026-12-29

### Nuevas funcionalidades

- **Extraer sin crear una carpeta.** Si un comprimido trae archivos sueltos, lo dice y eliges: sueltos en la misma carpeta o en una con su nombre. Si alguno ya existe, puedes sobrescribirlo ahí mismo.
- **Sobrescribir solo si es más nuevo.**

### Mejoras

- La pregunta sobre lo que ya existe es como en DOCFiles de escritorio: un archivo cada vez, con el tamaño y la fecha de los dos, y una casilla para contestar lo mismo a todos.

## [1.7.0] - 2026-12-28

### Nuevas funcionalidades

- **Elegir qué hacer con lo que ya existe** al copiar, mover y extraer: sustituir, conservar los dos u omitir, en cada archivo o en todos a la vez. Se ven el tamaño y la fecha de los dos y cuál es más reciente. De entrada nada se sustituye.
- **Combinar carpetas** con el mismo nombre, en lugar de crear siempre otra.
- **Menú de las pestañas** con una pulsación larga: duplicar, cerrar, reabrir la última cerrada y pestaña nueva. También en la barra lateral.

### Mejoras

- «Pestaña nueva» abre tu carpeta de inicio. Para repetir la que estás viendo está «Duplicar».

## [1.6.0] - 2026-12-28

### Nuevas funcionalidades

- **Extraer tiene su propio icono**, a la izquierda del de pegar, con cuántos comprimidos esperan y el porcentaje. Lo copiado y lo que hay por extraer ya no se mezclan. Comprimir enseña ahí su avance.
- **Extraer varios comprimidos a la vez**, aunque sean de tipos distintos. Si uno falla o pide contraseña, los demás siguen.

### Mejoras

- Los dos iconos abren el mismo panel: dejarlo aquí, ir a otra carpeta, vaciar, pestañas e historial. «Extraer en…» lo abre directamente.
- Al guardar un APK desde Aplicaciones, un aviso dice cómo se llama y «Ver en Descargas» lleva hasta él. Avisa aunque salgas de esa pantalla.

### Correcciones de errores

- Los APK guardados desde Aplicaciones llevaban la fecha en que se instaló la app y se perdían entre lo antiguo de Descargas. Ahora llevan la de hoy.

## [1.5.0] - 2026-12-27

### Nuevas funcionalidades

- **Tema claro.** En Ajustes → Aspecto: oscuro, claro o como el sistema. Al principio sigue oscuro. Las fotos y los vídeos se ven siempre sobre oscuro.
- **Color de las carpetas** a elegir: azul, azul apagado, gris claro o amarillo.
- **Iconos de Breeze**, los del escritorio KDE, si los prefieres a la hoja con la extensión. Hay uno para cada tipo de archivo, y Descargas, Documentos, Imágenes, Música y Vídeos llevan su símbolo.

### Mejoras

- Al cambiar un ajuste, la pantalla de Ajustes se queda donde estaba en lugar de volver arriba.

## [1.4.0] - 2026-12-27

### Nuevas funcionalidades

- **Guardar lo que compartes desde otras apps.** En el menú Compartir, elige DOCFiles+ para guardar un texto como archivo, o uno o varios archivos de cualquier tipo, en la carpeta que quieras: del móvil, de la nube o de un servidor.
- **Aparecer en «Abrir con» para todos los archivos**, en Ajustes. Sirve para copiar, por ejemplo, un libro recién descargado en lugar de abrirlo. Al principio sale solo con los comprimidos.

### Correcciones de errores

- Un documento de Office guardado dos veces en el mismo instante y con el mismo tamaño podía no subirse. Era muy improbable; ahora se compara también el contenido.

## [1.3.0] - 2026-12-27

### Nuevas funcionalidades

- **Actualizaciones desde la app.** Avisa cuando hay una versión nueva, enseña sus novedades y, si lo pides, la descarga, la comprueba y abre el instalador. Está en Ajustes → Actualizaciones.
- **Las subidas se ven siempre.** Una nube en la cabecera dice si algo se está subiendo, espera la red o necesita tu atención, y confirma cuando ha terminado. Cada archivo dice el motivo.
- **Ayuda con capturas** en Ajustes → Ayuda, con buscador, tareas paso a paso y todas las pulsaciones largas.
- **Abrir comprimidos desde el navegador u otra app.** En «Abrir con», DOCFiles+ deja explorarlos, extraerlos en la carpeta que elijas o copiarlos.
- **Solo una vez o Siempre** al elegir con qué app se abre un archivo.
- **Extraer en…** otra carpeta, desde el menú ⋮ de un comprimido.
- **Borrar para siempre** con una pulsación larga en Borrar, en el móvil. Siempre pregunta antes.

### Mejoras

- **Agrupar por día es de cada carpeta.** Se activa en Ordenar → «Agrupar esta carpeta por día» y las demás siguen con su orden. Si lo tenías activado, vuelve a activarlo en la carpeta que quieras.
- La pantalla de cambios pone delante lo que necesita tu atención, con el botón útil en cada fila. Un conflicto revisado se puede dar por visto.
- Los conflictos se marcan también en la lista, en las dos versiones del archivo.
- Tras actualizarse, la app sigue subiendo lo pendiente sin tener que abrirla.
- «Abrir en pestaña nueva» al mantener pulsado un favorito o una carpeta del historial.
- Icono nuevo, también para los iconos de un solo color de Android 13 y posteriores.

### Correcciones de errores

- En algunos móviles preguntaba siempre con qué app abrir cada archivo, porque Android no decía cuál se había elegido.
- El menú de un favorito salía arriba del todo en lugar de junto a él.

## [1.2.12] - 2026-12-26

Última versión sin actualizaciones desde la app.
