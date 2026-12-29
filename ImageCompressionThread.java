class ImageCompressionThread implements Runnable{
    private double mb = 0.0001;


    @Override
    public void run(){
        System.out.println("Imae thread 1"+mb);
    }


}
