# FEAT-007b — bibliothèque native de Plus : lecture des secteurs du lecteur USB pour la copie d'un disque.
# Aucune dépendance à l'édition de liens : liblaser et libdvdcss sont trouvés à l'exécution dans le libvlc.so de l'AAR
# (dlopen/dlsym), qui les exporte. Pas de nouvel AAR.
cmake_minimum_required(VERSION 3.22.1)
project(plusdisc C)
add_library(plusdisc SHARED plusdisc.c)
target_compile_options(plusdisc PRIVATE -Wall -Wextra -Werror -O2)
target_link_libraries(plusdisc PRIVATE dl log)
