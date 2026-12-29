#!/bin/bash
# Chunked mapping for one session. usage: chunk_map.sh WORKDIR   (needs db.db with matches, images/)
# Overlapping chunks (600 frames, step 400), 2 in parallel; merge in order; re-triangulate with all matches; bundle adjust.
W=$1; cd $W; LEN=${LEN:-600}; STEP=${STEP:-400}
ls images | sort > all.txt; N=$(wc -l < all.txt | tr -d ' ')
rm -rf chunks && mkdir chunks
starts=$(seq 0 $STEP $((N-1))); k=0
for s in $starts; do
  e=$((s+LEN)); [ $s -gt 0 ] && [ $((N-s)) -lt $((STEP/2)) ] && break   # last chunk would be tiny: earlier chunk covers it
  [ $e -gt $N ] && e=$N
  d=chunks/c$k; mkdir -p $d/sparse; sed -n "$((s+1)),${e}p" all.txt > $d/list.txt
  echo "chunk $k: frames $((s+1))-$e"; k=$((k+1)); [ $e -ge $N ] && break
done
K=$k
run() { d=chunks/c$1; colmap mapper --database_path db.db --image_path images --output_path $d/sparse --Mapper.image_list_path $d/list.txt --Mapper.ba_refine_principal_point 0 > $d/log.txt 2>&1;
  best=""; bn=0; for m in $d/sparse/*; do n=$(colmap model_analyzer --path $m 2>&1 | grep "Registered images" | sed -E 's/.*: //'); [ "${n:-0}" -gt $bn ] && { bn=$n; best=$m; }; done
  echo "chunk $1 done $(date +%T): best $best with $bn of $(wc -l < $d/list.txt) frames"; ln -sfn $(basename $best) $d/sparse/best; }
echo "== map chunks $(date)"
i=0; while [ $i -lt $K ]; do run $i & [ $((i+1)) -lt $K ] && run $((i+1)) & wait; i=$((i+2)); done
echo "== merge $(date)"
rm -rf merged && cp -R chunks/c0/sparse/best/ merged0 && cur=merged0
for i in $(seq 1 $((K-1))); do
  rm -rf m$i && mkdir m$i
  if colmap model_merger --input_path1 $cur --input_path2 chunks/c$i/sparse/best --output_path m$i > m$i.log 2>&1 && [ -f m$i/images.bin ]; then cur=m$i; echo "merged chunk $i: $(colmap model_analyzer --path $cur 2>&1 | grep 'Registered images' | sed -E 's/.*: //') frames"; else echo "merge of chunk $i FAILED (see m$i.log)"; fi
done
rm -rf merged && mv $cur merged; rm -rf merged0 m[0-9] m[0-9][0-9]
# a chunk that joined badly leaves cameras far from all the others (17 Oct: 172 frames of a weak first chunk); drop them
rm -rf merged_txt && mkdir merged_txt && colmap model_converter --input_path merged --output_path merged_txt --output_type TXT > /dev/null 2>&1
${PY:-python3} "$(dirname "$0")/drop_far.py" merged_txt > far.txt
if [ -s far.txt ]; then echo "dropping $(wc -l < far.txt | tr -d ' ') misplaced frames (far.txt)"; rm -rf clean && mkdir clean && colmap image_deleter --input_path merged --output_path clean --image_names_path far.txt > /dev/null 2>&1 && rm -rf merged && mv clean merged; fi
rm -rf merged_txt
echo "== triangulate $(date)"; rm -rf tri && mkdir tri
colmap point_triangulator --database_path db.db --image_path images --input_path merged --output_path tri --clear_points 1 2>&1 | grep Elapsed | tail -1
echo "== bundle adjust $(date)"; rm -rf final && mkdir final
rm -rf ba && mkdir ba && colmap bundle_adjuster --input_path tri --output_path ba --BundleAdjustment.refine_principal_point 0 2>&1 | grep Elapsed | tail -1
# a few points can run away in the adjustment (17 Oct: 114 of 311,527) and swamp the mean error: drop those over 4 px
colmap point_filtering --input_path ba --output_path final --max_reproj_error 4 > /dev/null 2>&1; rm -rf ba
colmap model_analyzer --path final 2>&1 | grep -E "Registered images|Points:|reprojection"
echo "== done $(date)"
