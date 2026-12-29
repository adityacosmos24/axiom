#!/bin/bash
# usage: run_session.sh WORKDIR VIDEO IMU_YAW_NPY
set -e
W=$1; V=$2; YAW=$3; P=python3; S=$(cd "$(dirname "$0")" && pwd)
mkdir -p $W/images $W/masks && cd $W
date; echo "== frames"; [ -f images/f0001.jpg ] || ffmpeg -v error -y -i "$V" -vf "fps=3,scale=1600:1200" -q:v 2 images/f%04d.jpg
$P -I -c "
import numpy as np, os
from PIL import Image
m=np.full((1200,1600),255,np.uint8); m[552:,:]=0; im=Image.fromarray(m)
[im.save('masks/'+f+'.png') for f in os.listdir('images')]"
date; echo "== features"; colmap feature_extractor --database_path db.db --image_path images --ImageReader.mask_path masks --ImageReader.camera_model OPENCV_FISHEYE --ImageReader.single_camera 1 --ImageReader.camera_params "740,740,800,600,0,0,0,0" 2>&1 | tail -1
date; echo "== pairs"; $P -I $S/pairs_yaw.py images $YAW 0 3 pairs.txt
date; echo "== match"; colmap matches_importer --database_path db.db --match_list_path pairs.txt --match_type pairs 2>&1 | grep -E 'Elapsed' | tail -1
sqlite3 db.db "select count(*), sum(rows>=15) from two_view_geometries;"
date; echo "== map"; rm -rf sparse && mkdir sparse && colmap mapper --database_path db.db --image_path images --output_path sparse --Mapper.ba_refine_principal_point 0 2>&1 | grep -E 'Elapsed' | tail -1
for m in sparse/*; do echo $m; colmap model_analyzer --path $m 2>&1 | grep -E 'Registered images|Points:|reprojection'; done
date; echo "== done"
